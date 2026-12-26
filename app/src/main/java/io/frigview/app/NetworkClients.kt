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
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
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

    private val authInterceptor = Interceptor { chain ->
        val orig = chain.request()
        if (orig.header("Authorization") != null) {
            chain.proceed(orig)
        } else {
            val token = cookieStore[orig.url.host]?.get("frigate_token")?.value
            if (!token.isNullOrBlank()) {
                chain.proceed(orig.newBuilder().header("Authorization", "Bearer $token").build())
            } else {
                chain.proceed(orig)
            }
        }
    }

    val okHttp: OkHttpClient by lazy {
        val ssl = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
        val disp = Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 48
        }
        OkHttpClient.Builder()
            .dispatcher(disp)
            .sslSocketFactory(ssl.socketFactory, trustAllManager)
            .hostnameVerifier { _, _ -> true }
            .cookieJar(cookieJar)
            .addInterceptor(authInterceptor)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    val streamOkHttp: OkHttpClient by lazy {
        val ssl = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
        val disp = Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 48
        }
        OkHttpClient.Builder()
            .dispatcher(disp)
            .sslSocketFactory(ssl.socketFactory, trustAllManager)
            .hostnameVerifier { _, _ -> true }
            .cookieJar(cookieJar)
            .addInterceptor(authInterceptor)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    fun buildImageLoader(context: Context): ImageLoader =
        ImageLoader.Builder(context)
            .okHttpClient(okHttp)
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

    private fun base(site: SiteConfig): String = site.baseUrl.trim().trimEnd('/')

    suspend fun ensureLogin(site: SiteConfig, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank() || site.username.isBlank()) return@withContext true
            val url = "${base(site)}/api/login"
            val last = loggedInHosts[url] ?: 0L
            if (!force && System.currentTimeMillis() - last < 30 * 60_000L) return@withContext true
            val payload = buildJsonObject {
                put("user", site.username)
                put("password", site.password)
            }.toString()
            val req = Request.Builder().url(url).post(payload.toRequestBody(jsonMedia)).build()
            runCatching {
                NetworkClients.okHttp.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        loggedInHosts[url] = System.currentTimeMillis()
                        true
                    } else false
                }
            }.getOrDefault(false)
        }

    private suspend fun getText(site: SiteConfig, path: String): String? =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext null
            ensureLogin(site)
            val url = "${base(site)}$path"
            fun call(): Pair<Int, String?> {
                val req = Request.Builder().url(url).get().build()
                return NetworkClients.okHttp.newCall(req).execute().use { r ->
                    r.code to if (r.isSuccessful) r.body?.string() else null
                }
            }
            val (code, body) = runCatching { call() }.getOrDefault(0 to null)
            if (code == 401 && site.username.isNotBlank()) {
                ensureLogin(site, force = true)
                return@withContext runCatching { call().second }.getOrNull()
            }
            body
        }

    suspend fun fetchBytes(site: SiteConfig, path: String): ByteArray? =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext null
            ensureLogin(site)
            val url = if (path.startsWith("http")) path else "${base(site)}$path"
            val req = Request.Builder().url(url).get().build()
            runCatching {
                NetworkClients.okHttp.newCall(req).execute().use { r ->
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
            runCatching { NetworkClients.okHttp.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun deleteEvent(site: SiteConfig, eventId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/events/$eventId"
            val req = Request.Builder().url(url).delete().build()
            runCatching { NetworkClients.okHttp.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun setEventSubLabel(site: SiteConfig, eventId: String, subLabel: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank() || subLabel.isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/events/$eventId/sub_label"
            val body = buildJsonObject { put("subLabel", subLabel.trim()) }.toString()
            val req = Request.Builder().url(url).post(body.toRequestBody(jsonMedia)).build()
            runCatching { NetworkClients.okHttp.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun setCameraToggle(site: SiteConfig, camera: String, feature: String, enabled: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val state = if (enabled) "ON" else "OFF"
            val url = "${base(site)}/api/$camera/$feature/set/$state"
            val req = Request.Builder().url(url).post("".toRequestBody(jsonMedia)).build()
            runCatching { NetworkClients.okHttp.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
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
            runCatching { NetworkClients.okHttp.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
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

        return NetworkClients.streamOkHttp.newWebSocket(rb.build(), object : WebSocketListener() {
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

    suspend fun getState(haUrl: String, token: String, entityId: String): String? =
        withContext(Dispatchers.IO) {
            if (haUrl.isBlank() || token.isBlank() || entityId.isBlank()) return@withContext null
            val url = "${haUrl.trim().trimEnd('/')}/api/states/${entityId.trim()}"
            val req = Request.Builder().url(url).header("Authorization", "Bearer ${token.trim()}").get().build()
            runCatching {
                NetworkClients.okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    json.parseToJsonElement(body).jsonObject["state"]?.jsonPrimitive?.contentOrNull
                }
            }.getOrNull()
        }

    suspend fun getBoolean(haUrl: String, token: String, entityId: String): Boolean? =
        getState(haUrl, token, entityId)?.let { it == "on" }

    suspend fun callService(
        haUrl: String,
        token: String,
        domain: String,
        service: String,
        data: JsonObject,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (haUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Home Assistant not configured"))
        }
        val url = "${haUrl.trim().trimEnd('/')}/api/services/$domain/$service"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .post(data.toString().toRequestBody(jsonMedia))
            .build()
        runCatching {
            NetworkClients.okHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HA answered ${resp.code}")
            }
        }
    }

    /**
     * Automatically infers the HA domain (`input_boolean`, `switch`, `light`, `siren`)
     * from the entity ID prefix so users can bind any HA switch/light/siren/input_boolean!
     */
    suspend fun setToggleEntity(
        haUrl: String,
        token: String,
        entityId: String,
        on: Boolean,
    ): Result<Unit> {
        val trimmed = entityId.trim()
        val domain = trimmed.substringBefore('.', "homeassistant")
        return callService(
            haUrl,
            token,
            domain,
            if (on) "turn_on" else "turn_off",
            buildJsonObject { put("entity_id", trimmed) },
        )
    }

    suspend fun setLock(haUrl: String, token: String, entityId: String, lock: Boolean): Result<Unit> =
        callService(
            haUrl,
            token,
            "lock",
            if (lock) "lock" else "unlock",
            buildJsonObject { put("entity_id", entityId.trim()) },
        )

    suspend fun speakCameraTts(haUrl: String, token: String, scriptEntity: String, message: String): Result<Unit> {
        val scriptName = scriptEntity.trim().removePrefix("script.")
        if (scriptName.isBlank()) return Result.failure(IllegalStateException("TTS script not set"))
        return callService(haUrl, token, "script", scriptName, buildJsonObject { put("message", message) })
    }
}
