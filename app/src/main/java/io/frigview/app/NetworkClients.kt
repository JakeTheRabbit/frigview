package io.frigview.app

import android.annotation.SuppressLint
import android.content.Context
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import javax.net.ssl.SSLException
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

    /**
     * Single shared OkHttp core (shared Dispatcher thread pool + shared ConnectionPool)
     * so per-site mTLS/header clients multiplex sockets & reuse threads instead of spawning
     * a brand-new thread pool and connection pool per Frigate/HA site.
     */
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 96
        maxRequestsPerHost = 32
    }
    private val sharedConnectionPool = ConnectionPool(16, 2, TimeUnit.MINUTES)
    private val baseOkHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(sharedDispatcher)
            .connectionPool(sharedConnectionPool)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private fun buildClient(site: SiteConfig?, streaming: Boolean, sendFrigateLogin: Boolean = true): OkHttpClient {
        val keyManagers = site?.let { loadKeyManagers(it.clientCertPath, it.clientCertPassword) }
        val trustSelfSigned = site?.allowSelfSignedTls ?: false
        val tm: X509TrustManager = if (trustSelfSigned) trustAllManager else defaultTrustManager
        val ssl = SSLContext.getInstance("TLS").apply {
            init(keyManagers, arrayOf<TrustManager>(tm), SecureRandom())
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
            if (!hasExplicitAuth && sendFrigateLogin) {
                val token = cookieStore[orig.url.host]?.get("frigate_token")?.value
                if (!token.isNullOrBlank()) {
                    rb.header("Authorization", "Bearer $token")
                }
            }
            chain.proceed(rb.build())
        }

        val b = baseOkHttp.newBuilder()
            .sslSocketFactory(ssl.socketFactory, tm)
            .cookieJar(if (sendFrigateLogin) cookieJar else CookieJar.NO_COOKIES)
            .addInterceptor(siteHeadersInterceptor)
            // Zero ping overhead on REST clients; 45s keepalive on streaming/WS clients (3x fewer radio wakeups than 15s).
            .pingInterval(if (streaming) 45L else 0L, TimeUnit.SECONDS)
            .readTimeout(if (streaming) 0L else 12L, TimeUnit.SECONDS)
        if (trustSelfSigned) b.hostnameVerifier { _, _ -> true }
        return b.build()
    }

    fun clientFor(site: SiteConfig, streaming: Boolean = false): OkHttpClient {
        val headersSig = site.customHeaders.joinToString("|") { "${it.key}=${it.value}" }
        val key = "${site.id}|$streaming|${site.clientCertPath}|${site.clientCertPassword.hashCode()}|${headersSig.hashCode()}|${site.proxyBasicUser}|${site.proxyBasicPass.hashCode()}|${site.allowSelfSignedTls}"
        return clientCache.getOrPut(key) { buildClient(site, streaming) }
    }

    /**
     * Home Assistant gets its own client. It must never see Frigate's proxy headers, cookies or login,
     * and since it carries the access token, certificates are only waved through on the home network.
     */
    fun haClientFor(site: SiteConfig, baseUrl: String): OkHttpClient {
        val trustSelfSigned = site.allowSelfSignedTls && isLanHost(hostOf(baseUrl))
        val key = "ha|${site.id}|$trustSelfSigned|${site.clientCertPath}|${site.clientCertPassword.hashCode()}"
        return clientCache.getOrPut(key) {
            val bare = site.copy(customHeaders = emptyList(), proxyBasicUser = "", allowSelfSignedTls = trustSelfSigned)
            buildClient(bare, streaming = false, sendFrigateLogin = false)
        }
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
            .memoryCache {
                MemoryCache.Builder(context)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.cacheDir, "coil_image_cache"))
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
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
    private val resolvedBases = TtlCache<String, String>(ttlMs = 5 * 60_000L)
    private val refusedLogins = ConcurrentHashMap<String, Long>()
    private val problems = ConcurrentHashMap<String, SiteProblem>()

    enum class SiteProblem { LOGIN, CERTIFICATE }

    /** Why the last request failed, when it was something other than not getting through. */
    fun problemWith(siteId: String): SiteProblem? = problems[siteId]

    fun clearResolvedHosts() {
        resolvedBases.clear()
        loggedInHosts.clear()
        refusedLogins.clear()
        problems.clear()
    }

    private fun cleanUrl(url: String): String = url.trim().trimEnd('/')

    private fun localCandidates(site: SiteConfig): List<String> =
        expandFrigateCandidates(site.baseUrl, isExternal = false)

    private fun externalCandidates(site: SiteConfig): List<String> =
        expandFrigateCandidates(site.externalUrl, isExternal = true)

    private fun allCandidates(site: SiteConfig): List<String> =
        (localCandidates(site) + externalCandidates(site)).distinct()

    fun effectiveBase(site: SiteConfig): String {
        val candidates = allCandidates(site)
        val cached = resolvedBases.getEvenStale(site.id)
        if (cached != null && cached in candidates) return cached
        return candidates.firstOrNull().orEmpty()
    }

    fun isUsingExternalProxy(site: SiteConfig): Boolean {
        val ext = externalCandidates(site)
        return ext.isNotEmpty() && effectiveBase(site) in ext
    }

    /** Probes a list of candidate URLs in parallel and returns the highest-priority reachable one. */
    private suspend fun probeFirstReachable(site: SiteConfig, candidates: List<String>): String? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val probeClient = NetworkClients.clientFor(site).newBuilder()
            .connectTimeout(2200, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
        var sawCertError = false
        val results = candidates.map { candidate ->
            async(Dispatchers.IO) {
                val ok = runCatching {
                    val req = Request.Builder().url("$candidate/api/version").get().build()
                    probeClient.newCall(req).execute().use { it.code in 200..499 }
                }.onFailure { err ->
                    if (err is SSLException) sawCertError = true
                }.getOrDefault(false)
                if (ok) candidate else null
            }
        }.map { it.await() }
        val winner = results.firstOrNull { it != null }
        if (winner == null && sawCertError) problems[site.id] = SiteProblem.CERTIFICATE
        winner
    }

    /**
     * Automatically selects the fastest reachable base URL for a site and caches the decision
     * for 5 minutes (invalidated immediately on network transition or failover).
     * Supports full URLs (skips guessing) AND bare hostnames like `frigate.home` (probes usual
     * protocol/port suspects in parallel).
     */
    suspend fun resolveActiveBase(site: SiteConfig, force: Boolean = false): String = withContext(Dispatchers.IO) {
        val local = localCandidates(site)
        val ext = externalCandidates(site)
        val all = (local + ext).distinct()
        if (all.isEmpty()) return@withContext ""
        // Single explicit URL configured: skip all guessing!
        if (all.size == 1) {
            resolvedBases.put(site.id, all.first())
            return@withContext all.first()
        }
        if (!force) {
            val cached = resolvedBases.getIfFresh(site.id)
            if (cached != null && cached in all) return@withContext cached
        }
        val chosen = probeFirstReachable(site, local)
            ?: probeFirstReachable(site, ext)
            ?: all.first()
        resolvedBases.put(site.id, chosen)
        chosen
    }

    private fun base(site: SiteConfig): String = effectiveBase(site)

    suspend fun testConnection(site: SiteConfig): Result<String> = withContext(Dispatchers.IO) {
        if (!site.hasAnyUrl()) return@withContext Result.failure(IllegalStateException("Enter a Frigate hostname or URL first"))
        if (site.clientCertPath.isNotBlank()) {
            NetworkClients.inspectClientCert(site.clientCertPath, site.clientCertPassword).onFailure {
                return@withContext Result.failure(IllegalStateException("mTLS cert error: ${it.message}"))
            }
        }
        val activeUrl = resolveActiveBase(site, force = true)
        if (activeUrl.isBlank()) return@withContext Result.failure(IllegalStateException("No valid URL configured"))
        refusedLogins.clear()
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
                val via = if (isUsingExternalProxy(site)) "External Proxy" else "Direct"
                val mtlsTag = if (site.clientCertPath.isNotBlank()) " + mTLS" else ""
                "Connected ($via$mtlsTag) at $activeUrl — $camCount cameras"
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
            // Repeating a wrong password every second can get the phone locked out.
            if (System.currentTimeMillis() - (refusedLogins[url] ?: 0L) < 30_000L) return@withContext false
            val payload = buildJsonObject {
                put("user", site.username)
                put("password", site.password)
            }.toString()
            val req = Request.Builder().url(url).post(payload.toRequestBody(jsonMedia)).build()
            runCatching {
                NetworkClients.clientFor(site).newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        loggedInHosts[url] = System.currentTimeMillis()
                        refusedLogins.remove(url)
                        true
                    } else {
                        if (resp.code == 401) refusedLogins[url] = System.currentTimeMillis()
                        false
                    }
                }
            }.getOrDefault(false)
        }

    private suspend fun getText(site: SiteConfig, path: String): String? =
        get(site, path, NetworkClients.clientFor(site)) { it.string() }

    /** Accepts a path or a full URL on either of the site's addresses. */
    suspend fun fetchBytes(site: SiteConfig, path: String): ByteArray? =
        get(site, relativePath(site, path), NetworkClients.clientFor(site)) { it.bytes() }

    /** Streams a file to disk. Frigate can take a while to put a long clip together before it answers. */
    suspend fun download(site: SiteConfig, path: String, dest: File): Boolean {
        val client = NetworkClients.clientFor(site).newBuilder().readTimeout(3, TimeUnit.MINUTES).build()
        return get(site, relativePath(site, path), client) { body ->
            dest.outputStream().use { out -> body.byteStream().copyTo(out) }
            true
        } ?: false
    }

    private fun relativePath(site: SiteConfig, url: String): String =
        allCandidates(site)
            .firstOrNull { it.isNotBlank() && url.startsWith("$it/") }
            ?.let { url.removePrefix(it) } ?: url

    private suspend fun <T : Any> get(site: SiteConfig, path: String, client: OkHttpClient, read: (ResponseBody) -> T): T? =
        withContext(Dispatchers.IO) {
            if (!site.hasAnyUrl()) return@withContext null
            ensureLogin(site)
            fun callOn(baseUrl: String): Pair<Int, T?> {
                val req = Request.Builder().url("$baseUrl$path").get().build()
                return client.newCall(req).execute().use { r ->
                    if (r.code == 401) problems[site.id] = SiteProblem.LOGIN else problems.remove(site.id)
                    r.code to if (r.isSuccessful) r.body?.let(read) else null
                }
            }
            val currentBase = base(site)
            val (code, body) = runCatching { callOn(currentBase) }.getOrElse {
                if (it is SSLException) problems[site.id] = SiteProblem.CERTIFICATE else problems.remove(site.id)
                0 to null
            }
            if (body != null) return@withContext body
            if (code == 401 && site.username.isNotBlank()) {
                ensureLogin(site, force = true)
                return@withContext runCatching { callOn(currentBase).second }.getOrNull()
            }
            // Try another address/candidate only when this one can't be reached. A 404 is a real answer.
            if (code != 0 && code !in 502..504) return@withContext null
            val remaining = allCandidates(site).filterNot { it == currentBase }
            if (remaining.isEmpty()) return@withContext null
            val alt = probeFirstReachable(site, remaining) ?: remaining.first()
            resolvedBases.put(site.id, alt)
            ensureLogin(site, force = true)
            runCatching { callOn(alt).second }.getOrNull()
        }

    /** Frigate's config with camera logins in it. Only Frigate admins get it. */
    suspend fun rawConfig(site: SiteConfig): String? = getText(site, "/api/config/raw")?.let { text ->
        // Newer versions wrap the file in a JSON string.
        runCatching { json.parseToJsonElement(text).jsonPrimitive.content }.getOrDefault(text)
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
        val go2rtcNames = ((root["go2rtc"] as? JsonObject)?.get("streams") as? JsonObject)?.keys?.takeIf { it.isNotEmpty() }
            ?: getText(site, "/api/go2rtc/streams")?.let { t -> runCatching { json.parseToJsonElement(t).jsonObject.keys }.getOrNull() }
            ?: emptySet()
        val sources = ((root["go2rtc"] as? JsonObject)?.get("streams") as? JsonObject).orEmpty().mapValues { (_, v) ->
            (if (v is JsonArray) v else listOf(v)).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }
        val list = mutableListOf<CameraInfo>()
        for ((camId, camVal) in camerasObj) {
            val obj = camVal.jsonObject
            val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!enabled) continue
            val live = (obj["live"] as? JsonObject)?.get("streams") as? JsonObject
            val liveNames = live?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()
            val (sub, main) = pickStreams(camId, liveNames, go2rtcNames)
            fun on(section: String) = ((obj[section] as? JsonObject)?.get("enabled") as? JsonPrimitive)?.booleanOrNull
            val features = buildMap {
                on("detect")?.let { put("detect", it) }
                on("record")?.let { put("recordings", it) }
                on("snapshots")?.let { put("snapshots", it) }
            }
            val hasPtz = obj["onvif"]?.jsonObject?.get("host")?.jsonPrimitive?.contentOrNull?.isNotBlank() == true ||
                camId.contains("ptz", ignoreCase = true)
            val zones = (obj["zones"] as? JsonObject)?.keys?.sorted() ?: emptyList()
            list.add(
                CameraInfo(
                    id = camId,
                    label = friendlyCameraName(camId),
                    subStream = sub,
                    mainStream = main,
                    isOutdoor = outdoorSet.contains(camId),
                    groups = camGroups[camId] ?: emptyList(),
                    zones = zones,
                    hasPtz = hasPtz,
                    features = features,
                    address = cameraAddress(main, sources),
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

    /**
     * Turns a camera feature (`detect`, `recordings`, `snapshots`) on or off.
     * True: Frigate accepted it. False: it failed. Null: sent over the live socket, because Frigate
     * before 0.18 has no web address for this. The socket then reports the new state.
     */
    suspend fun setCameraToggle(site: SiteConfig, camera: String, feature: String, enabled: Boolean): Boolean? =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val state = if (enabled) "ON" else "OFF"
            val body = buildJsonObject { put("value", state) }.toString().toRequestBody(jsonMedia)
            val req = Request.Builder().url("${base(site)}/api/camera/$camera/set/$feature").put(body).build()
            val code = runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.code } }.getOrDefault(0)
            when {
                code in 200..299 -> true
                code == 404 || code == 405 -> if (publish(site, "$camera/$feature/set", state)) null else false
                else -> false
            }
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

    fun objectSnapshotUrl(site: SiteConfig, eventId: String): String =
        "${base(site)}/api/events/$eventId/snapshot.jpg?crop=1&bbox=0&height=600"

    fun recordedFrameUrl(site: SiteConfig, camera: String, atSec: Double): String =
        "${base(site)}/api/$camera/recordings/${"%.1f".format(Locale.US, atSec)}/snapshot.jpg?height=360"

    fun previewGifUrl(site: SiteConfig, camera: String, startSec: Long, endSec: Long): String =
        "${base(site)}/api/$camera/start/$startSec/end/$endSec/preview.gif"

    fun latestSnapshotUrl(site: SiteConfig, camera: String): String =
        "${base(site)}/api/$camera/latest.jpg"

    suspend fun fetchSegments(
        site: SiteConfig,
        camera: String,
        afterSec: Long,
        beforeSec: Long,
    ): List<RecordingSegment> = fetchSegmentsOrNull(site, camera, afterSec, beforeSec).orEmpty()

    /** Null when Frigate didn't answer, which is not the same as nothing being recorded. */
    suspend fun fetchSegmentsOrNull(
        site: SiteConfig,
        camera: String,
        afterSec: Long,
        beforeSec: Long,
    ): List<RecordingSegment>? {
        val text = getText(site, "/api/$camera/recordings?after=$afterSec&before=$beforeSec") ?: return null
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return null
        val raw = arr.mapNotNull { el ->
            val o = el.jsonObject
            val s = o["start_time"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val e = o["end_time"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            s to e
        }
        return clipSegments(raw, afterSec, beforeSec)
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

    /** Frigate only takes camera movement over its live socket. A move runs until `STOP` is sent. */
    fun sendPtz(site: SiteConfig, camera: String, command: String): Boolean = publish(site, "$camera/ptz", command)

    private val liveSockets = ConcurrentHashMap<String, WebSocket>()

    private fun publish(site: SiteConfig, topic: String, payload: String): Boolean {
        val msg = buildJsonObject {
            put("topic", topic)
            put("payload", payload)
            put("retain", false)
        }
        return liveSockets[site.id]?.send(msg.toString()) ?: false
    }

    /**
     * Opens Frigate's live socket. It reports moving objects, feature switches, and real-time events,
     * and carries camera movement commands. [onClosed] fires once if the connection drops by itself.
     */
    fun openLiveSocket(
        site: SiteConfig,
        onActivity: (Map<String, List<String>>) -> Unit,
        onFeature: (camera: String, feature: String, on: Boolean) -> Unit,
        onClosed: () -> Unit,
        onEvent: ((eventId: String) -> Unit)? = null,
        registerForPtz: Boolean = true,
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

        val tracker = ActivityTracker()
        return NetworkClients.clientFor(site, streaming = true).newWebSocket(rb.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (registerForPtz) liveSockets[site.id] = webSocket
                // Frigate stays quiet about current activity until it is asked.
                webSocket.send("""{"topic":"onConnect","payload":"","retain":false}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { handleLiveMessage(text, tracker, onActivity, onFeature, onEvent) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dropped(webSocket)

            private fun dropped(webSocket: WebSocket) {
                if (registerForPtz) liveSockets.remove(site.id, webSocket)
                onClosed()
            }
        })
    }

    internal fun handleLiveMessage(
        text: String,
        tracker: ActivityTracker,
        onActivity: (Map<String, List<String>>) -> Unit,
        onFeature: (camera: String, feature: String, on: Boolean) -> Unit,
        onEvent: ((eventId: String) -> Unit)? = null,
    ) {
        val root = json.parseToJsonElement(text).jsonObject
        val topic = root["topic"]?.jsonPrimitive?.contentOrNull ?: return
        val payload = (root["payload"] as? JsonPrimitive)?.contentOrNull ?: return
        val parts = topic.split('/')
        when {
            topic == "camera_activity" -> {
                val cams = json.parseToJsonElement(payload).jsonObject
                tracker.snapshot(cams.mapValues { (_, v) ->
                    (v.jsonObject["objects"] as? JsonArray).orEmpty().mapIndexedNotNull { i, el ->
                        val o = el.jsonObject
                        val label = o["label"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                        val id = o["id"]?.jsonPrimitive?.contentOrNull ?: "$label-$i"
                        Triple(id, label, o["stationary"]?.jsonPrimitive?.booleanOrNull ?: false)
                    }
                })
                for ((cam, v) in cams) {
                    val cfg = v.jsonObject["config"] as? JsonObject ?: continue
                    for ((key, feature) in listOf("detect" to "detect", "record" to "recordings", "snapshots" to "snapshots")) {
                        cfg[key]?.jsonPrimitive?.booleanOrNull?.let { onFeature(cam, feature, it) }
                    }
                }
                onActivity(tracker.moving())
            }
            topic == "events" -> {
                val ev = json.parseToJsonElement(payload).jsonObject
                val after = ev["after"]?.jsonObject ?: return
                val id = after["id"]?.jsonPrimitive?.contentOrNull ?: return
                tracker.event(
                    type = ev["type"]?.jsonPrimitive?.contentOrNull ?: return,
                    camera = after["camera"]?.jsonPrimitive?.contentOrNull ?: return,
                    id = id,
                    label = after["label"]?.jsonPrimitive?.contentOrNull ?: return,
                    stationary = after["stationary"]?.jsonPrimitive?.booleanOrNull ?: false,
                )
                onActivity(tracker.moving())
                onEvent?.invoke(id)
            }
            parts.size == 3 && parts[2] == "state" && (payload == "ON" || payload == "OFF") ->
                onFeature(parts[0], parts[1], payload == "ON")
        }
    }
}

object HomeAssistantApi {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val resolvedHaBases = TtlCache<String, String>(ttlMs = 5 * 60_000L)

    fun clearResolvedHosts() {
        resolvedHaBases.clear()
    }

    private fun cleanUrl(url: String): String = url.trim().trimEnd('/')

    private fun localHaCandidates(site: SiteConfig): List<String> =
        expandHomeAssistantCandidates(site.haUrl, isExternal = false)

    private fun externalHaCandidates(site: SiteConfig): List<String> =
        expandHomeAssistantCandidates(site.haExternalUrl, isExternal = true)

    private fun allHaCandidates(site: SiteConfig): List<String> =
        (localHaCandidates(site) + externalHaCandidates(site)).distinct()

    fun effectiveHaBase(site: SiteConfig): String {
        val all = allHaCandidates(site)
        val cached = resolvedHaBases.getEvenStale(site.id)
        if (cached != null && cached in all) return cached
        return all.firstOrNull().orEmpty()
    }

    fun isUsingHaCloud(site: SiteConfig): Boolean {
        val base = effectiveHaBase(site)
        return base.lowercase().contains("nabu.casa") || base in externalHaCandidates(site)
    }

    private suspend fun probeFirstReachableHa(site: SiteConfig, candidates: List<String>): String? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val results = candidates.map { candidate ->
            async(Dispatchers.IO) {
                val probeClient = NetworkClients.haClientFor(site, candidate).newBuilder()
                    .connectTimeout(2000, TimeUnit.MILLISECONDS)
                    .readTimeout(2500, TimeUnit.MILLISECONDS)
                    .build()
                val ok = runCatching {
                    val req = buildHaReqBuilder(site, "$candidate/api/").get().build()
                    probeClient.newCall(req).execute().use { it.code in 200..499 }
                }.getOrDefault(false)
                if (ok) candidate else null
            }
        }.map { it.await() }
        results.firstOrNull { it != null }
    }

    /**
     * Resolves the fastest reachable Home Assistant URL with a 5-minute TTL cache.
     * Supports explicit URLs (skips guessing) AND bare hostnames like `homeassistant.local` or `xyz.ui.nabu.casa`.
     */
    suspend fun resolveActiveHaBase(site: SiteConfig, force: Boolean = false): String = withContext(Dispatchers.IO) {
        val local = localHaCandidates(site)
        val ext = externalHaCandidates(site)
        val all = (local + ext).distinct()
        if (all.isEmpty()) return@withContext ""
        if (all.size == 1) {
            resolvedHaBases.put(site.id, all.first())
            return@withContext all.first()
        }
        if (!force) {
            val cached = resolvedHaBases.getIfFresh(site.id)
            if (cached != null && cached in all) return@withContext cached
        }
        val chosen = probeFirstReachableHa(site, local)
            ?: probeFirstReachableHa(site, ext)
            ?: all.first()
        resolvedHaBases.put(site.id, chosen)
        chosen
    }

    /** Fetches all configured HA security entities concurrently (~5x faster than sequential calls). */
    suspend fun fetchSecuritySnapshot(site: SiteConfig, previous: HaSecuritySnapshot = HaSecuritySnapshot()): HaSecuritySnapshot =
        coroutineScope {
            if (!site.hasHaConfigured()) return@coroutineScope previous
            resolveActiveHaBase(site)
            val alarmsDef = async { if (site.alarmsEntity.isNotBlank()) getBoolean(site, site.alarmsEntity) else null }
            val floodDef = async { if (site.floodlightsEntity.isNotBlank()) getBoolean(site, site.floodlightsEntity) else null }
            val indoorDef = async { if (site.indoorLightsEntity.isNotBlank()) getBoolean(site, site.indoorLightsEntity) else null }
            val lockDef = async { if (site.lockEntity.isNotBlank()) lockStateOf(getState(site, site.lockEntity)) else null }
            val secondLockDef = async { if (site.secondLockEntity.isNotBlank()) lockStateOf(getState(site, site.secondLockEntity)) else null }
            val panelDef = async { if (site.alarmPanelEntity.isNotBlank()) getState(site, site.alarmPanelEntity) else null }
            val camLightDefs = site.cameraLightEntities.filterValues { it.isNotBlank() }.mapValues { (_, ent) ->
                async { getBoolean(site, ent) }
            }
            val camSirenDefs = site.cameraSirenEntities.filterValues { it.isNotBlank() }.mapValues { (_, ent) ->
                async { getBoolean(site, ent) }
            }
            val alarms = alarmsDef.await()
            val flood = floodDef.await()
            val indoor = indoorDef.await()
            val lock = lockDef.await()
            val secondLock = secondLockDef.await()
            val panel = panelDef.await()
            val camLights = camLightDefs.mapNotNull { (camId, d) -> d.await()?.let { camId to it } }.toMap()
            val camSirens = camSirenDefs.mapNotNull { (camId, d) -> d.await()?.let { camId to it } }.toMap()
            previous.copy(
                connected = alarms != null || flood != null || indoor != null || lock != null || secondLock != null || panel != null || camLights.isNotEmpty() || camSirens.isNotEmpty(),
                alarmsOn = alarms ?: previous.alarmsOn,
                floodlightsOn = flood ?: previous.floodlightsOn,
                indoorLightsOn = indoor ?: previous.indoorLightsOn,
                lockLocked = lock,
                secondLockLocked = secondLock,
                cameraLightsOn = previous.cameraLightsOn + camLights,
                cameraSirensOn = previous.cameraSirensOn + camSirens,
                alarmPanelState = panel ?: previous.alarmPanelState,
            )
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
        val local = localHaCandidates(site)
        val ext = externalHaCandidates(site)
        return if (current in local) ext.firstOrNull().orEmpty() else local.firstOrNull().orEmpty()
    }

    suspend fun testHaConnection(site: SiteConfig): Result<String> = withContext(Dispatchers.IO) {
        if (!site.hasHaConfigured()) {
            return@withContext Result.failure(IllegalStateException("Enter Home Assistant hostname/URL & Long-Lived Token"))
        }
        val active = resolveActiveHaBase(site, force = true)
        if (active.isBlank()) return@withContext Result.failure(IllegalStateException("No Home Assistant URL configured"))
        val req = buildHaReqBuilder(site, "$active/api/").get().build()
        runCatching {
            NetworkClients.haClientFor(site, active).newCall(req).execute().use { resp ->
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
                    active in externalHaCandidates(site) -> "External HA Proxy"
                    else -> "Local Home Assistant"
                }
                "Connected via $via ($active)"
            }
        }
    }

    suspend fun getState(site: SiteConfig, entityId: String): String? =
        withContext(Dispatchers.IO) {
            if (!site.hasHaConfigured() || entityId.isBlank()) return@withContext null
            fun callOn(baseUrl: String): String? {
                val url = "$baseUrl/api/states/${entityId.trim()}"
                val req = buildHaReqBuilder(site, url).get().build()
                return NetworkClients.haClientFor(site, baseUrl).newCall(req).execute().use { resp ->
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
                    resolvedHaBases.put(site.id, alt)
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
        fun callOn(baseUrl: String): Result<Unit> = runCatching {
            val url = "$baseUrl/api/services/$domain/$service"
            val req = buildHaReqBuilder(site, url)
                .post(data.toString().toRequestBody(jsonMedia))
                .build()
            NetworkClients.haClientFor(site, baseUrl).newCall(req).execute().use { resp ->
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
                resolvedHaBases.put(site.id, alt)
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

    suspend fun setLock(site: SiteConfig, entityId: String, lock: Boolean): Result<Unit> {
        val trimmed = entityId.trim()
        if (trimmed.isBlank()) return Result.failure(IllegalStateException("Door entity not set"))
        val (domain, service) = doorServiceFor(trimmed, lock)
        val payload = if (domain == "script") buildJsonObject { } else buildJsonObject { put("entity_id", trimmed) }
        return callService(site, domain, service, payload)
    }

    suspend fun speakCameraTts(site: SiteConfig, scriptEntity: String, message: String): Result<Unit> {
        val scriptName = scriptEntity.trim().removePrefix("script.")
        if (scriptName.isBlank()) return Result.failure(IllegalStateException("TTS script not set"))
        return callService(site, "script", scriptName, buildJsonObject { put("message", message) })
    }
}
