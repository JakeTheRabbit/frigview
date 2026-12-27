package io.frigview.app

import android.annotation.SuppressLint
import android.content.Context
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object NetworkClients {
    private val cookieStore = ConcurrentHashMap<String, MutableMap<String, Cookie>>()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val map = cookieStore.getOrPut(url.host) { ConcurrentHashMap() }
            for (c in cookies) map[c.name] = c
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            return cookieStore[url.host]?.values?.toList() ?: emptyList()
        }
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val sitesByHost = ConcurrentHashMap<String, SiteConfig>()
    private val clientCache = ConcurrentHashMap<String, OkHttpClient>()

    private val defaultTrustManager: X509TrustManager by lazy {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }
        tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun hostOf(url: String): String? =
        runCatching { java.net.URI(url.trim()).host?.lowercase() }.getOrNull()

    fun syncSiteConfigs(sites: List<SiteConfig>) {
        sitesByHost.clear()
        for (site in sites) {
            hostOf(site.baseUrl)?.let { sitesByHost[it] = site }
            hostOf(site.externalUrl)?.let { sitesByHost[it] = site }
        }
        clientCache.clear()
        FrigateApi.clearResolvedHosts()
        HomeAssistantApi.clearResolvedHosts()
    }

    private fun loadKeyManagers(certPath: String, password: String): Array<KeyManager>? {
        if (certPath.isBlank()) return null
        val file = File(certPath)
        if (!file.exists()) return null
        return runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            FileInputStream(file).use { fis ->
                ks.load(fis, password.toCharArray())
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, password.toCharArray())
            kmf.keyManagers
        }.getOrNull()
    }

    fun inspectClientCert(certPath: String, password: String): Result<String> = runCatching {
        val file = File(certPath)
        if (!file.exists()) error("Certificate file not found")
        val ks = KeyStore.getInstance("PKCS12")
        FileInputStream(file).use { fis -> ks.load(fis, password.toCharArray()) }
        val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) }
            ?: ks.aliases().toList().firstOrNull()
            ?: error("No certificate entry in PKCS#12 file")
        val cert = ks.getCertificate(alias) as? X509Certificate ?: error("Not an X.509 certificate")
        val subject = cert.subjectX500Principal.name
        val cn = subject.split(',').firstOrNull { it.trim().startsWith("CN=", ignoreCase = true) }?.trim() ?: alias
        val exp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cert.notAfter)
        "✓ $cn · exp $exp"
    }

    private fun buildClient(site: SiteConfig?, streaming: Boolean): OkHttpClient {
        val keyManagers = site?.let { loadKeyManagers(it.clientCertPath, it.clientCertPassword) }
        val trustSelfSigned = site?.allowSelfSignedTls ?: true
        val tm: X509TrustManager = if (trustSelfSigned) trustAllManager else defaultTrustManager
        val ssl = SSLContext.getInstance("TLS").apply {
            init(keyManagers, arrayOf<TrustManager>(tm), SecureRandom())
        }
        val disp = Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 48
        }
        val siteHeadersInterceptor = Interceptor { chain ->
            val orig = chain.request()
            val rb = orig.newBuilder()
            var hasExplicitAuth = orig.header("Authorization") != null
            site?.customHeaders?.forEach { h ->
                val k = h.key.trim()
                val v = h.value.trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    rb.header(k, v)
                    if (k.equals("Authorization", ignoreCase = true)) hasExplicitAuth = true
                }
            }
            if (!hasExplicitAuth && site != null && site.proxyBasicUser.isNotBlank()) {
                rb.header("Authorization", Credentials.basic(site.proxyBasicUser.trim(), site.proxyBasicPass))
                hasExplicitAuth = true
            }
            if (!hasExplicitAuth) {
                val token = cookieStore[orig.url.host]?.get("frigate_token")?.value
                if (!token.isNullOrBlank()) {
                    rb.header("Authorization", "Bearer $token")
                }
            }
            chain.proceed(rb.build())
        }

        val b = OkHttpClient.Builder()
            .dispatcher(disp)
            .sslSocketFactory(ssl.socketFactory, tm)
            .cookieJar(cookieJar)
            .addInterceptor(siteHeadersInterceptor)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
        if (trustSelfSigned) b.hostnameVerifier { _, _ -> true }
        b.readTimeout(if (streaming) 0L else 12L, TimeUnit.SECONDS)
        return b.build()
    }

    fun clientFor(site: SiteConfig, streaming: Boolean = false): OkHttpClient {
        val headersSig = site.customHeaders.joinToString("|") { "${it.key}=${it.value}" }
        val key = "${site.id}|$streaming|${site.clientCertPath}|${site.clientCertPassword.hashCode()}|${headersSig.hashCode()}|${site.proxyBasicUser}|${site.proxyBasicPass.hashCode()}|${site.allowSelfSignedTls}"
        return clientCache.getOrPut(key) { buildClient(site, streaming) }
    }

    fun clientForUrl(url: String, streaming: Boolean = false): OkHttpClient {
        val host = hostOf(url)
        val site = host?.let { sitesByHost[it] }
        return if (site != null) clientFor(site, streaming) else if (streaming) streamOkHttp else okHttp
    }

    val okHttp: OkHttpClient by lazy { buildClient(null, streaming = false) }
    val streamOkHttp: OkHttpClient by lazy { buildClient(null, streaming = true) }

    fun buildImageLoader(context: Context): ImageLoader =
        ImageLoader.Builder(context)
            .callFactory(Call.Factory { req -> clientForUrl(req.url.toString(), streaming = false).newCall(req) })
            .crossfade(false)
            .build()

    fun cookieHeaderFor(url: String): String {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return ""
        return cookieStore[host]?.values?.joinToString("; ") { "${it.name}=${it.value}" } ?: ""
    }

    fun frigateTokenFor(url: String): String? {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return null
        return cookieStore[host]?.get("frigate_token")?.value
    }
}

object FrigateApi {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val loggedInHosts = ConcurrentHashMap<String, Long>()
    private val resolvedBases = ConcurrentHashMap<String, String>()

    fun clearResolvedHosts() {
        resolvedBases.clear()
        loggedInHosts.clear()
    }

    private fun cleanUrl(url: String): String = url.trim().trimEnd('/')

    fun effectiveBase(site: SiteConfig): String {
        val local = cleanUrl(site.baseUrl)
        val ext = cleanUrl(site.externalUrl)
        val cached = resolvedBases[site.id]
        if (cached != null && (cached == local || cached == ext) && cached.isNotBlank()) return cached
        return local.ifBlank { ext }
    }

    fun isUsingExternalProxy(site: SiteConfig): Boolean {
        val ext = cleanUrl(site.externalUrl)
        return ext.isNotBlank() && effectiveBase(site) == ext
    }

    /**
     * Automatically selects the fastest reachable base URL for a site:
     * tries local LAN `baseUrl` first (2s timeout), and seamlessly fails over
     * to `externalUrl` (Pangolin / Cloudflare Access / Nginx / Caddy reverse proxy) when off LAN.
     */
    suspend fun resolveActiveBase(site: SiteConfig): String = withContext(Dispatchers.IO) {
        val local = cleanUrl(site.baseUrl)
        val ext = cleanUrl(site.externalUrl)
        if (local.isBlank()) {
            if (ext.isNotBlank()) resolvedBases[site.id] = ext
            return@withContext ext
        }
        if (ext.isBlank()) {
            resolvedBases[site.id] = local
            return@withContext local
        }
        val probeClient = NetworkClients.clientFor(site).newBuilder()
            .connectTimeout(2200, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
        val localReachable = runCatching {
            val req = Request.Builder().url("$local/api/version").get().build()
            probeClient.newCall(req).execute().use { it.code in 200..499 }
        }.getOrDefault(false)
        val chosen = if (localReachable) local else ext
        resolvedBases[site.id] = chosen
        chosen
    }

    private fun base(site: SiteConfig): String = effectiveBase(site)

    suspend fun testConnection(site: SiteConfig): Result<String> = withContext(Dispatchers.IO) {
        if (!site.hasAnyUrl()) return@withContext Result.failure(IllegalStateException("Enter a Frigate URL or External Proxy URL first"))
        if (site.clientCertPath.isNotBlank()) {
            NetworkClients.inspectClientCert(site.clientCertPath, site.clientCertPassword).onFailure {
                return@withContext Result.failure(IllegalStateException("mTLS cert error: ${it.message}"))
            }
        }
        val activeUrl = resolveActiveBase(site)
        if (activeUrl.isBlank()) return@withContext Result.failure(IllegalStateException("No valid URL configured"))
        ensureLogin(site, force = true)
        val client = NetworkClients.clientFor(site)
        val req = Request.Builder().url("$activeUrl/api/config").get().build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        401, 403 -> " (check custom headers / proxy auth / Frigate credentials)"
                        404 -> " (check reverse proxy base path)"
                        else -> ""
                    }
                    error("HTTP ${resp.code}$hint")
                }
                val text = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(text).jsonObject
                val camCount = root["cameras"]?.jsonObject?.size ?: 0
                val via = if (isUsingExternalProxy(site)) "External Proxy" else "Direct URL"
                val mtlsTag = if (site.clientCertPath.isNotBlank()) " + mTLS" else ""
                "Connected via $via$mtlsTag ($camCount cameras)"
            }
        }
    }

    suspend fun ensureLogin(site: SiteConfig, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val b = base(site)
            if (b.isBlank() || site.username.isBlank()) return@withContext true
            val url = "$b/api/login"
            val last = loggedInHosts[url] ?: 0L
            if (!force && System.currentTimeMillis() - last < 30 * 60_000L) return@withContext true
            val payload = buildJsonObject {
                put("user", site.username)
                put("password", site.password)
            }.toString()
            val req = Request.Builder().url(url).post(payload.toRequestBody(jsonMedia)).build()
            runCatching {
                NetworkClients.clientFor(site).newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        loggedInHosts[url] = System.currentTimeMillis()
                        true
                    } else false
                }
            }.getOrDefault(false)
        }

    private suspend fun getText(site: SiteConfig, path: String): String? =
        withContext(Dispatchers.IO) {
            if (!site.hasAnyUrl()) return@withContext null
            ensureLogin(site)
            val client = NetworkClients.clientFor(site)
            fun callOn(baseUrl: String): Pair<Int, String?> {
                val req = Request.Builder().url("$baseUrl$path").get().build()
                return client.newCall(req).execute().use { r ->
                    r.code to if (r.isSuccessful) r.body?.string() else null
                }
            }
            val currentBase = base(site)
            val (code, body) = runCatching { callOn(currentBase) }.getOrDefault(0 to null)
            if (code == 401 && site.username.isNotBlank()) {
                ensureLogin(site, force = true)
                return@withContext runCatching { callOn(currentBase).second }.getOrNull()
            }
            if (body != null) return@withContext body
            // Automatic failover between LAN and External Reverse Proxy URL if request failed
            val alt = if (currentBase == cleanUrl(site.baseUrl)) cleanUrl(site.externalUrl) else cleanUrl(site.baseUrl)
            if (alt.isNotBlank() && alt != currentBase) {
                resolvedBases[site.id] = alt
                ensureLogin(site, force = true)
                return@withContext runCatching { callOn(alt).second }.getOrNull()
            }
            null
        }

    suspend fun fetchBytes(site: SiteConfig, path: String): ByteArray? =
        withContext(Dispatchers.IO) {
            if (!site.hasAnyUrl()) return@withContext null
            ensureLogin(site)
            val url = if (path.startsWith("http")) path else "${base(site)}$path"
            val req = Request.Builder().url(url).get().build()
            runCatching {
                NetworkClients.clientFor(site).newCall(req).execute().use { r ->
                    if (r.isSuccessful) r.body?.bytes() else null
                }
            }.getOrNull()
        }

    suspend fun fetchCameras(site: SiteConfig): List<CameraInfo> {
        val text = getText(site, "/api/config") ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()

        val camGroups = mutableMapOf<String, MutableList<String>>()
        val outsideFromFrigate = mutableSetOf<String>()
        root["camera_groups"]?.jsonObject?.forEach { (gName, gVal) ->
            val cams = gVal.jsonObject["cameras"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            for (c in cams) {
                camGroups.getOrPut(c) { mutableListOf() }.add(gName)
                if (gName.contains("out", ignoreCase = true) || gName.contains("ext", ignoreCase = true)) {
                    outsideFromFrigate.add(c)
                }
            }
        }
        val outdoorSet = if (site.outdoorCameras.isNotEmpty()) site.outdoorCameras.toSet() else outsideFromFrigate

        val camerasObj = root["cameras"]?.jsonObject ?: return emptyList()
        val list = mutableListOf<CameraInfo>()
        for ((camId, camVal) in camerasObj) {
            val obj = camVal.jsonObject
            val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!enabled) continue
            val streams = obj["live"]?.jsonObject?.get("streams")?.jsonObject
            var sub = "${camId}_sub"
            var main = camId
            if (streams != null) {
                streams["Sub"]?.jsonPrimitive?.contentOrNull?.let { sub = it }
                streams["Main"]?.jsonPrimitive?.contentOrNull?.let { main = it }
                if (!streams.containsKey("Sub") && streams.isNotEmpty()) {
                    sub = streams.values.first().jsonPrimitive.contentOrNull ?: sub
                }
            }
            val hasPtz = obj["onvif"]?.jsonObject?.get("host")?.jsonPrimitive?.contentOrNull?.isNotBlank() == true ||
                camId.contains("ptz", ignoreCase = true)
            list.add(
                CameraInfo(
                    id = camId,
                    label = friendlyCameraName(camId),
                    subStream = sub,
                    mainStream = main,
                    isOutdoor = outdoorSet.contains(camId),
                    groups = camGroups[camId] ?: emptyList(),
                    hasPtz = hasPtz,
                )
            )
        }
        val orderMap = site.outdoorCameras.withIndex().associate { it.value to it.index }
        return list.sortedWith(
            compareBy<CameraInfo> { if (it.isOutdoor) 0 else 1 }
                .thenBy { orderMap[it.id] ?: 999 }
                .thenBy { it.label }
        )
    }

    suspend fun fetchRecentEvents(
        site: SiteConfig,
        cameras: List<String> = emptyList(),
        limit: Int = 35,
    ): List<FrigateEvent> = searchEvents(site = site, cameras = cameras, limit = limit)

    suspend fun searchEvents(
        site: SiteConfig,
        cameras: List<String> = emptyList(),
        labels: List<String> = emptyList(),
        zones: List<String> = emptyList(),
        subLabels: List<String> = emptyList(),
        afterSec: Long? = null,
        beforeSec: Long? = null,
        limit: Int = 60,
    ): List<FrigateEvent> {
        val params = buildList {
            add("limit=$limit")
            if (cameras.isNotEmpty()) add("cameras=${cameras.joinToString(",")}")
            if (labels.isNotEmpty()) add("labels=${labels.joinToString(",")}")
            if (zones.isNotEmpty()) add("zones=${zones.joinToString(",")}")
            if (subLabels.isNotEmpty()) add("sub_labels=${subLabels.joinToString(",")}")
            if (afterSec != null) add("after=$afterSec")
            if (beforeSec != null) add("before=$beforeSec")
        }.joinToString("&")
        val text = getText(site, "/api/events?$params") ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val cam = o["camera"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val label = o["label"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val start = o["start_time"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val end = o["end_time"]?.jsonPrimitive?.doubleOrNull
            val data = o["data"]?.jsonObject
            val subLabel = when (val s = o["sub_label"]) {
                is JsonPrimitive -> s.contentOrNull
                is JsonArray -> s.firstOrNull()?.jsonPrimitive?.contentOrNull
                else -> null
            }?.takeIf { it.isNotBlank() }
            val plate = when (val p = data?.get("recognized_license_plate")) {
                is JsonPrimitive -> p.contentOrNull
                is JsonArray -> p.firstOrNull()?.jsonPrimitive?.contentOrNull
                else -> null
            }?.takeIf { it.isNotBlank() }
            val boxNorm = data?.get("box")?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull }?.takeIf { it.size == 4 }
            val desc = data?.get("description")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val evZones = o["zones"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            FrigateEvent(
                id = id,
                siteId = site.id,
                camera = cam,
                label = label,
                subLabel = subLabel,
                plate = plate,
                boxNorm = boxNorm,
                startTime = start,
                endTime = end,
                description = desc,
                hasClip = o["has_clip"]?.jsonPrimitive?.booleanOrNull ?: true,
                hasSnapshot = o["has_snapshot"]?.jsonPrimitive?.booleanOrNull ?: true,
                retainIndefinitely = o["retain_indefinitely"]?.jsonPrimitive?.booleanOrNull ?: false,
                zones = evZones,
            )
        }
    }

    suspend fun setEventRetain(site: SiteConfig, eventId: String, retain: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/events/$eventId/retain"
            val req = if (retain) {
                Request.Builder().url(url).post("".toRequestBody(jsonMedia)).build()
            } else {
                Request.Builder().url(url).delete().build()
            }
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun deleteEvent(site: SiteConfig, eventId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/events/$eventId"
            val req = Request.Builder().url(url).delete().build()
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun setEventSubLabel(site: SiteConfig, eventId: String, subLabel: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank() || subLabel.isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/events/$eventId/sub_label"
            val body = buildJsonObject { put("subLabel", subLabel.trim()) }.toString()
            val req = Request.Builder().url(url).post(body.toRequestBody(jsonMedia)).build()
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun setCameraToggle(site: SiteConfig, camera: String, feature: String, enabled: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val state = if (enabled) "ON" else "OFF"
            val url = "${base(site)}/api/$camera/$feature/set/$state"
            val req = Request.Builder().url(url).post("".toRequestBody(jsonMedia)).build()
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun fetchStats(site: SiteConfig): FrigateStats? {
        val text = getText(site, "/api/stats") ?: return null
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val detectors = mutableMapOf<String, Double>()
        root["detectors"]?.jsonObject?.forEach { (name, v) ->
            v.jsonObject["inference_speed"]?.jsonPrimitive?.doubleOrNull?.let { detectors[name] = it }
        }
        val storageObj = root["service"]?.jsonObject?.get("storage")?.jsonObject
        val recStorage = storageObj?.entries?.firstOrNull { it.key.contains("recordings") || it.key.contains("frigate") }?.value?.jsonObject
            ?: storageObj?.values?.firstOrNull()?.jsonObject
        val usedMb = recStorage?.get("used")?.jsonPrimitive?.doubleOrNull
        val freeMb = recStorage?.get("free")?.jsonPrimitive?.doubleOrNull
        val totalMb = recStorage?.get("total")?.jsonPrimitive?.doubleOrNull

        val camFps = mutableMapOf<String, Double>()
        val offline = mutableListOf<String>()
        root["cameras"]?.jsonObject?.forEach { (cam, v) ->
            val fps = v.jsonObject["camera_fps"]?.jsonPrimitive?.doubleOrNull ?: 0.0
            camFps[cam] = fps
            if (fps <= 0.01) offline.add(cam)
        }
        return FrigateStats(
            detectorInferenceMs = detectors,
            storageUsedGb = usedMb?.div(1024.0),
            storageFreeGb = freeMb?.div(1024.0),
            storageTotalGb = totalMb?.div(1024.0),
            cameraFps = camFps,
            offlineCameras = offline,
        )
    }

    fun mseWsUrl(site: SiteConfig, streamName: String): String {
        val b = base(site)
        val wsBase = when {
            b.startsWith("https://") -> "wss://" + b.removePrefix("https://")
            b.startsWith("http://") -> "ws://" + b.removePrefix("http://")
            else -> "ws://$b"
        }
        return "$wsBase/live/mse/api/ws?src=$streamName"
    }

    fun vodHlsUrl(site: SiteConfig, camera: String, startSec: Long, endSec: Long): String =
        "${base(site)}/vod/$camera/start/$startSec/end/$endSec/master.m3u8"

    fun clipMp4Url(site: SiteConfig, camera: String, startSec: Long, endSec: Long): String =
        "${base(site)}/api/$camera/start/$startSec/end/$endSec/clip.mp4"

    fun thumbnailUrl(site: SiteConfig, eventId: String): String =
        "${base(site)}/api/events/$eventId/thumbnail.jpg"

    fun latestSnapshotUrl(site: SiteConfig, camera: String): String =
        "${base(site)}/api/$camera/latest.jpg"

    suspend fun fetchSegments(
        site: SiteConfig,
        camera: String,
        afterSec: Long,
        beforeSec: Long,
    ): List<RecordingSegment> {
        val text = getText(site, "/api/$camera/recordings?after=$afterSec&before=$beforeSec") ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val s = o["start_time"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: return@mapNotNull null
            val e = o["end_time"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: return@mapNotNull null
            RecordingSegment(s, e)
        }
    }

    suspend fun fetchEventsInRange(
        site: SiteConfig,
        camera: String,
        afterSec: Long,
        beforeSec: Long,
    ): List<FrigateEvent> {
        val text = getText(site, "/api/events?cameras=$camera&after=$afterSec&before=$beforeSec&limit=100") ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val cam = o["camera"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val label = o["label"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val start = o["start_time"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val end = o["end_time"]?.jsonPrimitive?.doubleOrNull
            FrigateEvent(id = id, siteId = site.id, camera = cam, label = label, startTime = start, endTime = end)
        }
    }

    suspend fun fetchPtzPresets(site: SiteConfig, camera: String): List<String> {
        val text = getText(site, "/api/$camera/ptz/info") ?: return emptyList()
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        return obj["presets"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
    }

    suspend fun sendPtz(site: SiteConfig, camera: String, command: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/$camera/ptz/$command"
            val req = Request.Builder().url(url).post("".toRequestBody(jsonMedia)).build()
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    fun watchCameraActivity(
        site: SiteConfig,
        onActivity: (Map<String, List<String>>) -> Unit,
    ): WebSocket? {
        val b = base(site)
        if (b.isBlank()) return null
        val wsUrl = when {
            b.startsWith("https://") -> "wss://" + b.removePrefix("https://") + "/ws"
            b.startsWith("http://") -> "ws://" + b.removePrefix("http://") + "/ws"
            else -> "ws://$b/ws"
        }
        val rb = Request.Builder().url(wsUrl)
        val cookie = NetworkClients.cookieHeaderFor(wsUrl)
        if (cookie.isNotBlank()) rb.header("Cookie", cookie)
        NetworkClients.frigateTokenFor(wsUrl)?.let { rb.header("Authorization", "Bearer $it") }

        return NetworkClients.clientFor(site, streaming = true).newWebSocket(rb.build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val root = json.parseToJsonElement(text).jsonObject
                    if (root["topic"]?.jsonPrimitive?.contentOrNull != "camera_activity") return
                    val payloadStr = root["payload"]?.jsonPrimitive?.contentOrNull ?: return
                    val camsObj = json.parseToJsonElement(payloadStr).jsonObject
                    val active = mutableMapOf<String, List<String>>()
                    for ((cam, v) in camsObj) {
                        val objs = v.jsonObject["objects"]?.jsonArray ?: continue
                        val moving = objs.mapNotNull { o ->
                            val oo = o.jsonObject
                            val stationary = oo["stationary"]?.jsonPrimitive?.booleanOrNull ?: false
                            if (!stationary) oo["label"]?.jsonPrimitive?.contentOrNull else null
                        }.distinct()
                        if (moving.isNotEmpty()) active[cam] = moving
                    }
                    onActivity(active)
                }
            }
        })
    }
}

object HomeAssistantApi {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val resolvedHaBases = ConcurrentHashMap<String, String>()

    fun clearResolvedHosts() {
        resolvedHaBases.clear()
    }

    private fun cleanUrl(url: String): String = url.trim().trimEnd('/')

    fun effectiveHaBase(site: SiteConfig): String {
        val local = cleanUrl(site.haUrl)
        val ext = cleanUrl(site.haExternalUrl)
        val cached = resolvedHaBases[site.id]
        if (cached != null && (cached == local || cached == ext) && cached.isNotBlank()) return cached
        return local.ifBlank { ext }
    }

    fun isUsingHaCloud(site: SiteConfig): Boolean {
        val base = effectiveHaBase(site).lowercase()
        return base.contains("nabu.casa") || (site.haExternalUrl.isNotBlank() && base == cleanUrl(site.haExternalUrl).lowercase())
    }

    /**
     * Resolves the fastest reachable Home Assistant URL:
     * tries local LAN `haUrl` first (2s timeout) and seamlessly fails over to
     * `haExternalUrl` (Home Assistant Cloud Nabu Casa `https://<id>.ui.nabu.casa` or reverse proxy).
     */
    suspend fun resolveActiveHaBase(site: SiteConfig): String = withContext(Dispatchers.IO) {
        val local = cleanUrl(site.haUrl)
        val ext = cleanUrl(site.haExternalUrl)
        if (local.isBlank()) {
            if (ext.isNotBlank()) resolvedHaBases[site.id] = ext
            return@withContext ext
        }
        if (ext.isBlank()) {
            resolvedHaBases[site.id] = local
            return@withContext local
        }
        val probeClient = NetworkClients.clientFor(site).newBuilder()
            .connectTimeout(2000, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
        val localOk = runCatching {
            val req = buildHaReqBuilder(site, "$local/api/").get().build()
            probeClient.newCall(req).execute().use { it.code in 200..499 }
        }.getOrDefault(false)
        val chosen = if (localOk) local else ext
        resolvedHaBases[site.id] = chosen
        chosen
    }

    private fun buildHaReqBuilder(site: SiteConfig, url: String): Request.Builder {
        val rb = Request.Builder().url(url)
        site.haCustomHeaders.forEach { h ->
            val k = h.key.trim()
            val v = h.value.trim()
            if (k.isNotEmpty() && v.isNotEmpty()) rb.header(k, v)
        }
        if (site.haToken.isNotBlank()) {
            rb.header("Authorization", "Bearer ${site.haToken.trim()}")
        }
        return rb
    }

    private fun altHaBase(site: SiteConfig, current: String): String {
        val local = cleanUrl(site.haUrl)
        val ext = cleanUrl(site.haExternalUrl)
        return if (current == local) ext else local
    }

    suspend fun testHaConnection(site: SiteConfig): Result<String> = withContext(Dispatchers.IO) {
        if (!site.hasHaConfigured()) {
            return@withContext Result.failure(IllegalStateException("Enter Home Assistant URL (or Nabu Casa Cloud URL) & Long-Lived Token"))
        }
        val active = resolveActiveHaBase(site)
        if (active.isBlank()) return@withContext Result.failure(IllegalStateException("No Home Assistant URL configured"))
        val req = buildHaReqBuilder(site, "$active/api/").get().build()
        runCatching {
            NetworkClients.clientFor(site).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        401 -> " (check Long-Lived Access Token)"
                        403 -> " (check proxy headers / Nabu Casa remote access)"
                        else -> ""
                    }
                    error("HTTP ${resp.code}$hint")
                }
                val via = when {
                    active.lowercase().contains("nabu.casa") -> "Home Assistant Cloud (Nabu Casa)"
                    active == cleanUrl(site.haExternalUrl) && site.haExternalUrl.isNotBlank() -> "External HA Proxy"
                    else -> "Local Home Assistant"
                }
                "Connected via $via"
            }
        }
    }

    suspend fun getState(site: SiteConfig, entityId: String): String? =
        withContext(Dispatchers.IO) {
            if (!site.hasHaConfigured() || entityId.isBlank()) return@withContext null
            val client = NetworkClients.clientFor(site)
            fun callOn(baseUrl: String): String? {
                val url = "$baseUrl/api/states/${entityId.trim()}"
                val req = buildHaReqBuilder(site, url).get().build()
                return client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    json.parseToJsonElement(body).jsonObject["state"]?.jsonPrimitive?.contentOrNull
                }
            }
            val cur = effectiveHaBase(site)
            val primary = runCatching { callOn(cur) }.getOrNull()
            if (primary != null) return@withContext primary
            val alt = altHaBase(site, cur)
            if (alt.isNotBlank() && alt != cur) {
                val fallback = runCatching { callOn(alt) }.getOrNull()
                if (fallback != null) {
                    resolvedHaBases[site.id] = alt
                    return@withContext fallback
                }
            }
            null
        }

    suspend fun getBoolean(site: SiteConfig, entityId: String): Boolean? =
        getState(site, entityId)?.let { it == "on" }

    suspend fun callService(
        site: SiteConfig,
        domain: String,
        service: String,
        data: JsonObject,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!site.hasHaConfigured()) {
            return@withContext Result.failure(IllegalStateException("Home Assistant not configured"))
        }
        val client = NetworkClients.clientFor(site)
        fun callOn(baseUrl: String): Result<Unit> = runCatching {
            val url = "$baseUrl/api/services/$domain/$service"
            val req = buildHaReqBuilder(site, url)
                .post(data.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HA answered ${resp.code}")
            }
        }
        val cur = effectiveHaBase(site)
        val first = callOn(cur)
        if (first.isSuccess) return@withContext first
        val alt = altHaBase(site, cur)
        if (alt.isNotBlank() && alt != cur) {
            val second = callOn(alt)
            if (second.isSuccess) {
                resolvedHaBases[site.id] = alt
                return@withContext second
            }
        }
        first
    }

    suspend fun setToggleEntity(site: SiteConfig, entityId: String, on: Boolean): Result<Unit> {
        val trimmed = entityId.trim()
        val domain = trimmed.substringBefore('.', "homeassistant")
        return callService(
            site,
            domain,
            if (on) "turn_on" else "turn_off",
            buildJsonObject { put("entity_id", trimmed) },
        )
    }

    suspend fun setLock(site: SiteConfig, entityId: String, lock: Boolean): Result<Unit> =
        callService(
            site,
            "lock",
            if (lock) "lock" else "unlock",
            buildJsonObject { put("entity_id", entityId.trim()) },
        )

    suspend fun speakCameraTts(site: SiteConfig, scriptEntity: String, message: String): Result<Unit> {
        val scriptName = scriptEntity.trim().removePrefix("script.")
        if (scriptName.isBlank()) return Result.failure(IllegalStateException("TTS script not set"))
        return callService(site, "script", scriptName, buildJsonObject { put("message", message) })
    }
}
