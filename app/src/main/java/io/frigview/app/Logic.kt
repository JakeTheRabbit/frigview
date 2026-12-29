package io.frigview.app

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import kotlin.math.max
import kotlin.math.min

/** Decisions with no Android dependencies, kept apart so plain JVM tests can cover them. */

// ---------------------------------------------------------------- Known people and vehicles

/** Two parked-car boxes must overlap at least this much to count as the same spot. */
const val PARKED_IOU = 0.60f

/**
 * Matches an event against the plates, names and parked spots the user marked as known.
 *
 * There is deliberately no "looks similar" match: average colours mostly describe the camera's
 * background, so they silence strangers.
 */
fun matchKnownEntity(
    s: AppSettings,
    siteId: String,
    camera: String,
    isPerson: Boolean,
    plate: String?,
    subLabel: String?,
    description: String?,
    boxNorm: List<Float>?,
): KnownEntityMatch? {
    val nPlate = plate?.let(::normalizePlate)?.takeIf { it.isNotEmpty() }
    val nSub = subLabel?.let(::normalizePlate)?.takeIf { it.isNotEmpty() }
    val nDesc = description?.let(::normalizePlate)

    fun plateHit(known: String): Boolean =
        nPlate != null && (nPlate == known || (known.length >= 4 && nPlate.contains(known)))

    if (!isPerson) {
        for (ap in s.allowedPlates) {
            val known = normalizePlate(ap.plate)
            if (known.isEmpty()) continue
            val hit = plateHit(known) ||
                (nSub != null && (nSub == known || nSub == normalizePlate(ap.label))) ||
                (nDesc != null && known.length >= 4 && nDesc.contains(known))
            if (hit) return KnownEntityMatch(ap.label.ifBlank { ap.plate }, ap.notifyOnMatch)
        }
    }

    val wantedType = if (isPerson) "person" else "vehicle"
    val candidates = s.allowedCars.filter { it.entityType == wantedType }

    for (entity in candidates) {
        val known = entity.plate?.let(::normalizePlate).orEmpty()
        val names = listOfNotNull(entity.subLabel, entity.label).map(::normalizePlate)
        if ((!isPerson && known.isNotEmpty() && plateHit(known)) || (nSub != null && nSub in names)) {
            return KnownEntityMatch(entity.label, entity.notifyOnMatch)
        }
    }

    if (!isPerson && boxNorm != null) {
        for (car in candidates) {
            if (!car.isParked || car.siteId != siteId || car.camera != camera || car.boxNorm == null) continue
            // Its own plate would have matched above, so a different plate means another car took the spot.
            if (nPlate != null && !car.plate.isNullOrBlank()) continue
            if (boxIou(boxNorm, car.boxNorm) >= PARKED_IOU) {
                return KnownEntityMatch("Parked: ${car.label}", car.notifyOnMatch)
            }
        }
    }
    return null
}

fun normalizePlate(s: String): String = s.filter { it.isLetterOrDigit() }.uppercase()

fun boxIou(a: List<Float>, b: List<Float>): Float {
    if (a.size < 4 || b.size < 4) return 0f
    val ix1 = max(a[0], b[0])
    val iy1 = max(a[1], b[1])
    val ix2 = min(a[0] + a[2], b[0] + b[2])
    val iy2 = min(a[1] + a[3], b[1] + b[3])
    val inter = max(0f, ix2 - ix1) * max(0f, iy2 - iy1)
    val union = max(0f, a[2]) * max(0f, a[3]) + max(0f, b[2]) * max(0f, b[3]) - inter
    return if (union <= 1e-6f) 0f else inter / union
}

/** Remembers which events were handled, and notices when Frigate adds a plate or name later. */
class SeenEvents(private val capacity: Int = 1000) {
    private class Entry(var fingerprint: String, var judged: Boolean = false)

    private val entries = object : LinkedHashMap<String, Entry>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Entry>) = size > capacity
    }

    /** True for a new event, or for one already judged whose plate or name has changed since. */
    @Synchronized
    fun needsLook(key: String, plate: String?, subLabel: String?): Boolean {
        val fingerprint = "${plate.orEmpty()}|${subLabel.orEmpty()}"
        val old = entries[key]
        if (old == null) {
            entries[key] = Entry(fingerprint)
            return true
        }
        if (old.fingerprint == fingerprint) return false
        old.fingerprint = fingerprint
        return old.judged
    }

    @Synchronized
    fun isJudged(key: String): Boolean = entries[key]?.judged == true

    /** Call once an event has passed the user's filters. Muted events never come back later. */
    @Synchronized
    fun markJudged(key: String) {
        entries[key]?.judged = true
    }
}

// ---------------------------------------------------------------- Live activity

/** Which objects are moving on each camera, from Frigate's snapshot and its running events. */
class ActivityTracker {
    private data class Obj(val label: String, val moving: Boolean)

    private val cameras = mutableMapOf<String, MutableMap<String, Obj>>()

    @Synchronized
    fun snapshot(objects: Map<String, List<Triple<String, String, Boolean>>>) {
        cameras.clear()
        for ((cam, list) in objects) {
            cameras[cam] = list.associateTo(mutableMapOf()) { (id, label, stationary) -> id to Obj(clean(label), !stationary) }
        }
    }

    @Synchronized
    fun event(type: String, camera: String, id: String, label: String, stationary: Boolean) {
        val objs = cameras.getOrPut(camera) { mutableMapOf() }
        if (type == "end") objs.remove(id) else objs[id] = Obj(clean(label), !stationary)
    }

    @Synchronized
    fun moving(): Map<String, List<String>> = cameras
        .mapValues { (_, objs) -> objs.values.filter { it.moving }.map { it.label }.distinct() }
        .filterValues { it.isNotEmpty() }

    private fun clean(label: String) = label.removeSuffix("-verified")
}

// ---------------------------------------------------------------- Streams

/**
 * Picks the low and full quality stream names for a camera.
 *
 * [live] is the camera's `live.streams` map and [known] is every stream go2rtc serves. Frigate often
 * lists only the sub stream under `live`, so the main one is worked out from the go2rtc names.
 */
fun pickStreams(camId: String, live: Map<String, String>, known: Set<String>): Pair<String, String> {
    fun isSub(name: String) = name.endsWith("_sub", ignoreCase = true) || name.endsWith("-sub", ignoreCase = true)
    fun named(key: String) = live.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
    fun exists(name: String) = known.isEmpty() || name in known

    val sub = named("Sub")
        ?: live.values.firstOrNull(::isSub)
        ?: live.values.firstOrNull()
        ?: listOf("${camId}_sub", camId, "${camId}_main").firstOrNull { it in known }
        ?: "${camId}_sub"

    val stem = if (isSub(sub)) sub.dropLast(4) else sub
    val main = named("Main")
        ?: live.values.firstOrNull { !isSub(it) && exists(it) }
        ?: listOf("${stem}_main", "${camId}_main", stem, camId).firstOrNull { it in known }
        ?: if (known.isEmpty()) camId else sub
    return sub to main
}

// ---------------------------------------------------------------- Playback time

/** Trims recordings to the window that was asked for, as Frigate does when it builds the video. */
fun clipSegments(raw: List<Pair<Double, Double>>, windowStartSec: Long, windowEndSec: Long): List<RecordingSegment> {
    val lo = windowStartSec * 1000L
    val hi = windowEndSec * 1000L
    return raw.sortedBy { it.first }.mapNotNull { (s, e) ->
        val startMs = (s * 1000).toLong()
        val clippedStart = startMs.coerceAtLeast(lo)
        val clippedEnd = (e * 1000).toLong().coerceAtMost(hi)
        if (clippedEnd <= clippedStart) null
        else RecordingSegment(clippedStart, clippedEnd, trimmedMs = clippedStart - startMs)
    }
}

/**
 * Frigate starts the first clip on the keyframe before the window, so the video can run slightly
 * longer than the window. Gives that extra back to the first segment.
 */
private fun alignToVideo(segments: List<RecordingSegment>, vodDurationMs: Long): List<RecordingSegment> {
    val first = segments.firstOrNull() ?: return segments
    if (vodDurationMs <= 0L || first.trimmedMs <= 0L) return segments
    val extra = (vodDurationMs - segments.sumOf { it.endMs - it.startMs }).coerceIn(0L, first.trimmedMs)
    return if (extra == 0L) segments else listOf(first.copy(startMs = first.startMs - extra)) + segments.drop(1)
}

fun epochMsToVodMs(epochMs: Long, windowStartSec: Long, segments: List<RecordingSegment>, vodDurationMs: Long): Long {
    if (segments.isEmpty()) {
        val raw = (epochMs - windowStartSec * 1000L).coerceAtLeast(0L)
        return if (vodDurationMs > 0L) raw.coerceAtMost(vodDurationMs) else raw
    }
    var accMs = 0L
    for (seg in alignToVideo(segments, vodDurationMs)) {
        if (epochMs <= seg.startMs) return accMs
        if (epochMs <= seg.endMs) return accMs + (epochMs - seg.startMs)
        accMs += seg.endMs - seg.startMs
    }
    return if (vodDurationMs > 0L) accMs.coerceAtMost(vodDurationMs) else accMs
}

fun vodMsToEpochMs(vodMs: Long, windowStartSec: Long, segments: List<RecordingSegment>, vodDurationMs: Long): Long {
    if (segments.isEmpty()) return windowStartSec * 1000L + vodMs.coerceAtLeast(0L)
    var remaining = vodMs.coerceAtLeast(0L)
    for (seg in alignToVideo(segments, vodDurationMs)) {
        val dur = seg.endMs - seg.startMs
        // Where two clips meet, it is the start of the next one, matching epochMsToVodMs.
        if (remaining < dur) return seg.startMs + remaining
        remaining -= dur
    }
    return segments.last().endMs
}

/**
 * True where there is nothing to play. Just before a clip counts as the clip, and so do the last two
 * minutes, which Frigate may not have written down yet.
 */
fun inRecordingGap(ms: Long, segments: List<RecordingSegment>, nowMs: Long): Boolean =
    nowMs - ms > 120_000L && segments.none { ms in it.startMs - 5000L..it.endMs + 2000L }

/**
 * Judged by when something started, so what happened during the silence doesn't all arrive once it ends.
 * [camKey] is "site:camera".
 */
fun NotificationPrefs.silenced(camKey: String, startSec: Double): Boolean =
    startSec < maxOf(snoozeUntilEpochSec, snoozedCameras[camKey] ?: 0L)

/** Zero minutes ends the silence now. */
fun NotificationPrefs.silence(camKey: String, minutes: Int, nowSec: Long): NotificationPrefs =
    copy(snoozedCameras = snoozedCameras + (camKey to nowSec + minutes * 60L))

/** The picture inside a single WebP file, header included, without the file around it. */
fun webpPicture(file: ByteArray): ByteArray? {
    var at = 12
    while (at + 8 <= file.size) {
        val size = (0..3).sumOf { (file[at + 4 + it].toInt() and 0xFF) shl (8 * it) }
        val end = at + 8 + size + (size and 1)
        if (size < 0 || end > file.size) return null
        if (String(file, at, 4, Charsets.US_ASCII) == "VP8 ") return file.copyOfRange(at, end)
        at = end
    }
    return null
}

/** Android can only write WebP stills. The moving kind is the same pictures in a small wrapper. Loops for ever. */
fun animatedWebp(pictures: List<ByteArray>, width: Int, height: Int, frameMs: Int): ByteArray {
    fun le(value: Int, bytes: Int) = ByteArray(bytes) { (value shr (8 * it)).toByte() }
    fun chunk(name: String, data: ByteArray) = name.toByteArray(Charsets.US_ASCII) + le(data.size, 4) + data + ByteArray(data.size and 1)
    val size = le(width - 1, 3) + le(height - 1, 3)
    val out = java.io.ByteArrayOutputStream()
    out.write("WEBP".toByteArray(Charsets.US_ASCII))
    out.write(chunk("VP8X", byteArrayOf(2, 0, 0, 0) + size))
    out.write(chunk("ANIM", ByteArray(6)))
    // Placed at 0,0, each drawn over the last.
    pictures.forEach { out.write(chunk("ANMF", ByteArray(6) + size + le(frameMs, 3) + byteArrayOf(2) + it)) }
    return chunk("RIFF", out.toByteArray())
}

val SILENCE_CHOICES = listOf(15 to "15 min", 60 to "1 hour", 480 to "8 hours")

/** Stepping into a gap: back lands near the end of the clip before it, forward on the next clip. */
fun stepOverGap(fromMs: Long, toMs: Long, segments: List<RecordingSegment>): Long {
    if (segments.any { toMs in it.startMs until it.endMs }) return toMs
    return if (toMs < fromMs) segments.lastOrNull { it.endMs <= toMs }?.let { maxOf(it.startMs, it.endMs - 3000L) } ?: toMs
    else segments.firstOrNull { it.startMs >= toMs }?.startMs ?: toMs
}

// ---------------------------------------------------------------- Connections and secrets

/** True for addresses that only exist on a private network, where self-signed certificates are normal. */
fun isLanHost(host: String?): Boolean {
    val h = host?.trim('[', ']')?.lowercase().orEmpty()
    if (h.isEmpty()) return false
    if (':' in h) return h == "::1" || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80")
    val parts = h.split('.')
    val ip = parts.mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
    if (parts.size == 4 && ip.size == 4) {
        return ip[0] == 10 || ip[0] == 127 ||
            (ip[0] == 172 && ip[1] in 16..31) ||
            (ip[0] == 192 && ip[1] == 168) ||
            (ip[0] == 169 && ip[1] == 254) ||
            (ip[0] == 100 && ip[1] in 64..127)
    }
    return parts.size == 1 || listOf(".local", ".lan", ".home", ".internal", ".home.arpa").any { h.endsWith(it) }
}

fun hostOf(url: String): String? {
    val t = url.trim()
    if (t.isEmpty()) return null
    val withScheme = if ("://" in t) t else "http://$t"
    return runCatching { URI(withScheme).host?.lowercase() }.getOrNull()
}

private val HAS_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

/**
 * Splits a scheme-less host input (e.g. `frigate.home`, `192.168.1.50:5000`, `home.example.com/frigate`,
 * `[::1]:8971`) into `(authority, hostOnly, explicitPort, path)`.
 */
private fun parseBareHostInput(raw: String): Quad? {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    val slashIdx = trimmed.indexOf('/')
    val authority = if (slashIdx >= 0) trimmed.substring(0, slashIdx) else trimmed
    val path = if (slashIdx >= 0) trimmed.substring(slashIdx) else ""
    if (authority.isBlank()) return null

    // Handle optional userinfo (user:pass@host:port) and IPv6 brackets ([::1]:5000)
    val afterAt = authority.substringAfter('@')
    val (hostOnly, port) = if (afterAt.startsWith('[')) {
        val close = afterAt.indexOf(']')
        if (close < 0) return null
        val h = afterAt.substring(0, close + 1)
        val rest = afterAt.substring(close + 1)
        val p = if (rest.startsWith(':')) rest.substring(1).toIntOrNull() else null
        h to p
    } else {
        val colon = afterAt.lastIndexOf(':')
        val p = if (colon > 0) afterAt.substring(colon + 1).toIntOrNull() else null
        if (p != null) afterAt.substring(0, colon) to p else afterAt to null
    }
    return Quad(authority, hostOnly, port, path)
}

private data class Quad(val authority: String, val hostOnly: String, val port: Int?, val path: String)

/**
 * Expands a Frigate address into candidate URLs to probe.
 * - Full URLs (`http://...` or `https://...`) are returned verbatim with zero guessing.
 * - Bare hostnames (e.g. `frigate.home`, `192.168.1.50`, `frigate.home:5000`, `frigate.example.com/frigate`)
 *   expand into the usual protocol & port suspects in priority order.
 */
fun expandFrigateCandidates(raw: String, isExternal: Boolean = false): List<String> {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return emptyList()
    if (HAS_SCHEME.containsMatchIn(trimmed)) return listOf(trimmed)
    val (authority, hostOnly, port, path) = parseBareHostInput(trimmed) ?: return emptyList()
    if (port != null) {
        return when (port) {
            5000, 80 -> listOf("http://$authority$path", "https://$authority$path")
            else -> listOf("https://$authority$path", "http://$authority$path")
        }
    }
    val lan = !isExternal && isLanHost(hostOnly)
    return if (lan) {
        listOf(
            "https://$authority$path",
            "https://$authority:8971$path",
            "http://$authority:5000$path",
            "http://$authority$path",
        )
    } else {
        listOf(
            "https://$authority$path",
            "http://$authority$path",
            "https://$authority:8971$path",
            "http://$authority:5000$path",
        )
    }
}

/**
 * Expands a Home Assistant address into candidate URLs to probe.
 * - Full URLs (`http://...` or `https://...`) are returned verbatim with zero guessing.
 * - Bare hostnames (e.g. `homeassistant.local`, `ha.home`, `xyz.ui.nabu.casa`) expand to common HA ports/protocols.
 */
fun expandHomeAssistantCandidates(raw: String, isExternal: Boolean = false): List<String> {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return emptyList()
    if (HAS_SCHEME.containsMatchIn(trimmed)) return listOf(trimmed)
    val (authority, hostOnly, port, path) = parseBareHostInput(trimmed) ?: return emptyList()
    if (port != null) {
        return when (port) {
            8123, 80 -> listOf("http://$authority$path", "https://$authority$path")
            else -> listOf("https://$authority$path", "http://$authority$path")
        }
    }
    val isCloudOrExternal = isExternal || hostOnly.lowercase().contains("nabu.casa") || !isLanHost(hostOnly)
    return if (isCloudOrExternal) {
        listOf(
            "https://$authority$path",
            "http://$authority:8123$path",
            "https://$authority:8123$path",
            "http://$authority$path",
        )
    } else {
        listOf(
            "http://$authority:8123$path",
            "https://$authority$path",
            "https://$authority:8123$path",
            "http://$authority$path",
        )
    }
}

/** Normalizes an RTSP base address, accepting bare hostnames like `frigate.home` -> `rtsp://frigate.home:8554`. */
fun normalizeRtspUrl(raw: String): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    if (HAS_SCHEME.containsMatchIn(trimmed)) return trimmed
    val (authority, _, port, path) = parseBareHostInput(trimmed) ?: return "rtsp://$trimmed"
    return if (port != null) "rtsp://$authority$path" else "rtsp://$authority:8554$path"
}

private val URL_LOGIN = Regex("(?<=://)[^/@]+@")

/** The same connection without anything that lets someone log in. */
fun SiteConfig.withoutSecrets(): SiteConfig = copy(
    baseUrl = baseUrl.replace(URL_LOGIN, ""),
    externalUrl = externalUrl.replace(URL_LOGIN, ""),
    rtspBaseUrl = rtspBaseUrl.replace(URL_LOGIN, ""),
    haUrl = haUrl.replace(URL_LOGIN, ""),
    haExternalUrl = haExternalUrl.replace(URL_LOGIN, ""),
    password = "",
    cameraPasswords = cameraPasswords.mapValues { "" },
    proxyBasicPass = "",
    haToken = "",
    customHeaders = customHeaders.map { it.copy(value = "") },
    haCustomHeaders = haCustomHeaders.map { it.copy(value = "") },
)

/**
 * Importing a config that was shared without logins keeps the logins already on this phone, but only
 * while the addresses are unchanged. Otherwise a shared config could send them to another server.
 */
fun SiteConfig.keepingSecretsOf(old: SiteConfig?): SiteConfig {
    if (old == null) return this
    fun same(a: String, b: String) = a.replace(URL_LOGIN, "").trim().trimEnd('/') == b.replace(URL_LOGIN, "").trim().trimEnd('/')
    fun headers(new: List<CustomHeader>, had: List<CustomHeader>) = new.map { h ->
        if (h.value.isNotBlank()) h else h.copy(value = had.firstOrNull { it.key.equals(h.key, ignoreCase = true) }?.value.orEmpty())
    }
    var out = this
    if (same(baseUrl, old.baseUrl) && same(externalUrl, old.externalUrl)) {
        out = out.copy(
            baseUrl = if ('@' in baseUrl) baseUrl else old.baseUrl,
            externalUrl = if ('@' in externalUrl) externalUrl else old.externalUrl,
            password = password.ifBlank { old.password },
            cameraPasswords = cameraPasswords.mapValues { (name, value) -> value.ifBlank { old.cameraPasswords[name].orEmpty() } },
            proxyBasicPass = proxyBasicPass.ifBlank { old.proxyBasicPass },
            customHeaders = headers(customHeaders, old.customHeaders),
            clientCertPath = clientCertPath.ifBlank { old.clientCertPath },
            clientCertPassword = clientCertPassword.ifBlank { old.clientCertPassword },
        )
    }
    if (same(rtspBaseUrl, old.rtspBaseUrl) && '@' !in rtspBaseUrl) out = out.copy(rtspBaseUrl = old.rtspBaseUrl)
    if (same(haUrl, old.haUrl) && same(haExternalUrl, old.haExternalUrl)) {
        out = out.copy(
            haToken = haToken.ifBlank { old.haToken },
            haCustomHeaders = headers(haCustomHeaders, old.haCustomHeaders),
        )
    }
    return out
}

/**
 * XGView, the older sister app, has one fixed work site and one fixed home site. This turns its
 * exported settings into FrigView's list of sites. Anything else is returned as it came.
 *
 * XGView had the work door, alarm, indoor lights and speech script built in, so its export does not
 * mention them. Anything else it leaves out had XGView's default, which is not always FrigView's.
 */
fun xgViewToFrigView(root: JsonObject): JsonObject {
    if ("sites" in root || ("workSite" !in root && "homeSite" !in root)) return root
    val alerts = root["notifPrefs"] as? JsonObject
    val builtIn = mapOf(
        "lockEntity" to "lock.front_door",
        "alarmPanelEntity" to "alarm_control_panel.alarmo",
        "indoorLightsEntity" to "input_boolean.indoor_floodlights",
        "ttsScriptEntity" to "script.camera_tts",
    )
    val defaults = mapOf(
        "allowSelfSignedTls" to JsonPrimitive(true),
        "alarmsEntity" to JsonPrimitive("input_boolean.outside_camera_siren_switch"),
        "floodlightsEntity" to JsonPrimitive("input_boolean.outdoor_floodlights"),
    )
    val sites = listOf("workSite" to "workEnabled", "homeSite" to "homeEnabled").mapNotNull { (key, alertKey) ->
        val site = root[key] as? JsonObject ?: return@mapNotNull null
        val extra = if (key == "workSite") builtIn.mapValues { JsonPrimitive(it.value) } else emptyMap()
        JsonObject(defaults + site + extra + mapOf("notificationsEnabled" to (alerts?.get(alertKey) ?: JsonPrimitive(true))))
    }
    return JsonObject(root + mapOf("sites" to JsonArray(sites)) + listOfNotNull(root["activeSite"]?.let { "activeSiteId" to it }))
}

/**
 * A file with only camera passwords: {"server": "Work", "cameraPasswords": {"FRIGATE_CAM_PASS": "..."}}.
 * Frigate never hands these out itself. Null if [root] is something else.
 */
fun withCameraPasswords(sites: List<SiteConfig>, root: JsonObject): List<SiteConfig>? {
    if ("sites" in root) return null
    val passwords = (root["cameraPasswords"] as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.content.orEmpty() } ?: return null
    val server = (root["server"] as? JsonPrimitive)?.content.orEmpty().trim()
    if (sites.none { it.name.equals(server, ignoreCase = true) }) return null
    return sites.map { if (it.name.equals(server, ignoreCase = true)) it.copy(cameraPasswords = it.cameraPasswords + passwords) else it }
}

const val SETTINGS_VERSION = 1

/** Brings settings saved by an older version up to date. */
fun migrateSettings(s: AppSettings): AppSettings {
    if (s.settingsVersion >= SETTINGS_VERSION) return s
    return s.copy(
        settingsVersion = SETTINGS_VERSION,
        // This used to default to on for everyone. Keep it only where a home address uses https.
        sites = s.sites.map { site ->
            val needsIt = listOf(site.baseUrl, site.haUrl).any { it.trim().startsWith("https", ignoreCase = true) && isLanHost(hostOf(it)) }
            site.copy(allowSelfSignedTls = site.allowSelfSignedTls && needsIt)
        },
        // Marking a car as known used to silence every later car in that spot.
        allowedCars = s.allowedCars.map { if (it.id.startsWith("known-")) it.copy(isParked = false) else it },
    )
}

private val CAMERA_URL = Regex("""rtsp://([^:/@\s"']+):([^\s"'/]+)@([^:/\s"']+)""")
private val SECRET_NAME = Regex("""\{(FRIGATE_\w+)\}""")

/** Finds the login for the camera at [address] in Frigate's own config, which may only name the password. */
fun cameraLoginFrom(rawConfig: String, address: String, passwords: Map<String, String>): CameraLogin? {
    val (_, user, password) = CAMERA_URL.findAll(rawConfig).firstOrNull { it.groupValues[3] == address }?.groupValues ?: return null
    fun fill(s: String) = SECRET_NAME.replace(s) { m ->
        passwords[m.groupValues[1]]?.ifBlank { null } ?: throw TalkRefused("add ${m.groupValues[1]} under this server in Settings")
    }
    // A plus sign is a plain character here, not a space.
    fun decode(s: String) = if (SECRET_NAME.containsMatchIn(s)) fill(s) else java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    return CameraLogin(decode(user), decode(password))
}

/** The password names Frigate's config uses for its cameras. */
fun cameraPasswordNames(rawConfig: String): List<String> =
    CAMERA_URL.findAll(rawConfig).flatMap { SECRET_NAME.findAll(it.groupValues[2]) }.map { it.groupValues[1] }.distinct().toList()

private val STREAM_URL = Regex("""(rtsp|http)s?://[^\s#"']+""")

/** The camera behind a go2rtc stream, following streams that only point at another stream. */
fun cameraAddress(stream: String, sources: Map<String, List<String>>, depth: Int = 0): String {
    for (source in sources[stream].orEmpty()) {
        // The address can sit inside an ffmpeg command.
        val url = STREAM_URL.find(source)?.value ?: continue
        val host = hostOf(url) ?: continue
        if (host != "127.0.0.1" && host != "localhost") return host
        val next = url.substringBefore('?').substringAfterLast('/')
        if (depth < 3) cameraAddress(next, sources, depth + 1).let { if (it.isNotEmpty()) return it }
    }
    return ""
}

/** Null means unknown: jammed, moving, offline and unreachable are not "unlocked". */
fun lockStateOf(haState: String?): Boolean? = when (haState) {
    "locked" -> true
    "unlocked" -> false
    else -> null
}

// ---------------------------------------------------------------- Performance, Battery & Eco Engine

/**
 * Bounded exponential backoff for unreachable servers/sockets so the phone radio can sleep
 * instead of hammering offline hosts every few seconds.
 */
class AdaptiveBackoff(
    private val initialMs: Long = 10_000L,
    private val maxMs: Long = 60_000L,
) {
    private var currentMs = initialMs

    @Synchronized
    fun nextDelayMs(): Long {
        val delay = currentMs
        currentMs = (currentMs * 2L).coerceAtMost(maxMs)
        return delay
    }

    @Synchronized
    fun reset() {
        currentMs = initialMs
    }
}

/** Lightweight TTL cache for LAN/External host probes so we don't fire /api/version on every poll. */
class TtlCache<K, V>(
    private val ttlMs: Long,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private data class Entry<V>(val value: V, val expiresAtMs: Long)
    private val map = java.util.concurrent.ConcurrentHashMap<K, Entry<V>>()

    fun getIfFresh(key: K): V? {
        val e = map[key] ?: return null
        return if (nowMs() < e.expiresAtMs) e.value else null
    }

    fun getEvenStale(key: K): V? = map[key]?.value

    fun put(key: K, value: V) {
        map[key] = Entry(value, nowMs() + ttlMs)
    }

    fun remove(key: K) {
        map.remove(key)
    }

    fun clear() {
        map.clear()
    }
}

/**
 * Fast, thread-safe, allocation-minimal clock formatter for the 120fps VerticalScrubTimeline ruler.
 * Avoids SimpleDateFormat + Date object churn inside Canvas.draw().
 */
fun formatRulerClock(epochMs: Long, includeSeconds: Boolean, tzOffsetMs: Int): String {
    val localSec = Math.floorDiv(epochMs + tzOffsetMs, 1000L)
    val secOfDay = Math.floorMod(localSec, 86_400L).toInt()
    val hour = secOfDay / 3600
    val minute = (secOfDay % 3600) / 60
    val second = secOfDay % 60
    val len = if (includeSeconds) 8 else 5
    val chars = CharArray(len)
    chars[0] = ('0'.code + hour / 10).toChar()
    chars[1] = ('0'.code + hour % 10).toChar()
    chars[2] = ':'
    chars[3] = ('0'.code + minute / 10).toChar()
    chars[4] = ('0'.code + minute % 10).toChar()
    if (includeSeconds) {
        chars[5] = ':'
        chars[6] = ('0'.code + second / 10).toChar()
        chars[7] = ('0'.code + second % 10).toChar()
    }
    return String(chars)
}

/**
 * Decides whether a camera tile should allocate a hardware video decoder right now or stay in
 * ultra-low-power Snapshot Eco mode (~10x less battery & data).
 */
fun shouldStreamLive(ecoMode: Boolean, hasMotion: Boolean, userPinned: Boolean = false): Boolean =
    !ecoMode || hasMotion || userPinned

/** Filters unread alerts strictly to the active Frigate site/profile. */
fun filterAlertsForSite(alerts: List<PendingAlert>, siteId: String): List<PendingAlert> =
    alerts.filter { it.siteId == siteId }

/** Restores a recently swiped-away alert in chronological order (newest first) without duplicates. */
fun restoreAlert(alerts: List<PendingAlert>, restored: PendingAlert): List<PendingAlert> =
    (alerts.filterNot { it.id == restored.id } + restored).sortedByDescending { it.timestampSec }

/** Which video pane is currently focused inside the Scrub screen. */
enum class ScrubVideoFocus { SPLIT, RECORDED, LIVE }

/**
 * Double-tapping either the Recorded or Live video in Scrub maximizes just that pane;
 * double-tapping it again restores the side-by-side Split view.
 */
fun toggleScrubVideoFocus(current: ScrubVideoFocus, target: ScrubVideoFocus): ScrubVideoFocus =
    if (current == target || target == ScrubVideoFocus.SPLIT) ScrubVideoFocus.SPLIT else target

/** Timeline zoom preset with matching adaptive skip increments and ruler tick intervals. */
data class ScrubZoomLevel(
    val spanMs: Long,
    val label: String,
    val smallStepMs: Long,
    val smallLabel: String,
    val bigStepMs: Long,
    val bigLabel: String,
    val majorTickMs: Long,
    val minorDivisions: Int,
)

/**
 * Full timeline zoom scale from a whole 24-hour day down to 5-second precision,
 * with skip buttons that automatically scale to the active zoom level.
 */
val SCRUB_ZOOM_LEVELS = listOf(
    ScrubZoomLevel(86_400_000L, "24h", 1_800_000L, "30m", 7_200_000L, "2h", 10_800_000L, 3),
    ScrubZoomLevel(43_200_000L, "12h", 900_000L, "15m", 3_600_000L, "1h", 7_200_000L, 4),
    ScrubZoomLevel(21_600_000L, "6h", 300_000L, "5m", 1_800_000L, "30m", 3_600_000L, 4),
    ScrubZoomLevel(10_800_000L, "3h", 300_000L, "5m", 900_000L, "15m", 1_800_000L, 6),
    ScrubZoomLevel(3_600_000L, "1h", 60_000L, "1m", 600_000L, "10m", 600_000L, 5),
    ScrubZoomLevel(1_200_000L, "20m", 30_000L, "30s", 300_000L, "5m", 180_000L, 6),
    ScrubZoomLevel(300_000L, "5m", 10_000L, "10s", 60_000L, "1m", 60_000L, 6),
    ScrubZoomLevel(60_000L, "1m", 5_000L, "5s", 15_000L, "15s", 10_000L, 5),
    ScrubZoomLevel(15_000L, "15s", 1_000L, "1s", 5_000L, "5s", 2_000L, 4),
    ScrubZoomLevel(5_000L, "5s", 500L, "0.5s", 2_000L, "2s", 1_000L, 5),
)

const val DEFAULT_SCRUB_ZOOM_INDEX = 4 // 1h default; zoom out up to 24h or in down to 5s

fun scrubZoomLevel(index: Int): ScrubZoomLevel =
    SCRUB_ZOOM_LEVELS[index.coerceIn(0, SCRUB_ZOOM_LEVELS.lastIndex)]

// ---------------------------------------------------------------- Review camera & area filters

enum class ReviewAreaKind { OUTDOOR, GROUP, ZONE }

data class ReviewAreaOption(
    val kind: ReviewAreaKind,
    val key: String,
    val label: String,
)

/** Collects selectable areas (Outdoor, Frigate camera groups, and Frigate camera zones) for the Review tab. */
fun reviewAreaOptions(cameras: List<CameraInfo>): List<ReviewAreaOption> {
    val out = mutableListOf<ReviewAreaOption>()
    if (cameras.any { it.isOutdoor }) {
        out.add(ReviewAreaOption(ReviewAreaKind.OUTDOOR, "Outdoor", "Outdoor"))
    }
    cameras.flatMap { it.groups }.distinct().sorted().forEach { group ->
        if (!group.equals("Outdoor", ignoreCase = true)) {
            out.add(ReviewAreaOption(ReviewAreaKind.GROUP, group, friendlyCameraName(group)))
        }
    }
    val existingLabels = out.map { it.label.lowercase() }.toSet()
    cameras.flatMap { it.zones }.distinct().sorted().forEach { zone ->
        val label = friendlyCameraName(zone)
        out.add(
            ReviewAreaOption(
                kind = ReviewAreaKind.ZONE,
                key = zone,
                label = if (label.lowercase() in existingLabels) "$label (zone)" else label,
            )
        )
    }
    return out
}

/** Camera IDs belonging to a selected Review area. */
fun camerasInArea(cameras: List<CameraInfo>, area: ReviewAreaOption): List<String> = when (area.kind) {
    ReviewAreaKind.OUTDOOR -> cameras.filter { it.isOutdoor }.map { it.id }
    ReviewAreaKind.GROUP -> cameras.filter { area.key in it.groups }.map { it.id }
    ReviewAreaKind.ZONE -> cameras.filter { area.key in it.zones }.map { it.id }
}

/** Filters pending alerts by optional camera and/or area selection. */
fun filterAlertsByCameraAndArea(
    alerts: List<PendingAlert>,
    cameras: List<CameraInfo>,
    cameraId: String?,
    area: ReviewAreaOption?,
): List<PendingAlert> {
    val allowedByArea = area?.let { camerasInArea(cameras, it).toSet() }
    return alerts.filter { alert ->
        (cameraId == null || alert.camera == cameraId) &&
            (allowedByArea == null || alert.camera in allowedByArea)
    }
}

/**
 * Resolves the `(cameras, zones)` query parameters for Frigate `/api/events`
 * given an optional camera filter and/or area filter.
 * Returns `null` if the selected camera and area are mutually exclusive (0 possible matches).
 */
fun resolveEventQueryFilters(
    cameras: List<CameraInfo>,
    cameraId: String?,
    area: ReviewAreaOption?,
): Pair<List<String>, List<String>>? {
    if (area == null) return listOfNotNull(cameraId) to emptyList()
    return when (area.kind) {
        ReviewAreaKind.ZONE -> {
            if (cameraId != null) {
                val cam = cameras.firstOrNull { it.id == cameraId }
                if (cam != null && cam.zones.isNotEmpty() && area.key !in cam.zones) return null
            }
            listOfNotNull(cameraId) to listOf(area.key)
        }
        ReviewAreaKind.OUTDOOR, ReviewAreaKind.GROUP -> {
            val areaCams = camerasInArea(cameras, area)
            if (areaCams.isEmpty()) return null
            if (cameraId != null) {
                if (cameraId !in areaCams) return null
                listOf(cameraId) to emptyList()
            } else {
                areaCams to emptyList()
            }
        }
    }
}

// ---------------------------------------------------------------- Main view camera visibility

/** Returns only cameras not hidden by the user on the main live view for [siteId]. */
fun filterVisibleCameras(
    cameras: List<CameraInfo>,
    siteId: String,
    hiddenCameras: Set<String>,
): List<CameraInfo> = cameras.filterNot { "$siteId:${it.id}" in hiddenCameras }

/** Toggles whether a camera is hidden on the main live view. */
fun toggleHiddenCamera(
    hiddenCameras: Set<String>,
    siteId: String,
    cameraId: String,
): Set<String> {
    val key = "$siteId:$cameraId"
    return if (key in hiddenCameras) hiddenCameras - key else hiddenCameras + key
}

// ---------------------------------------------------------------- Arbitrary timeline scrub & clip range

/** Maps a vertical pixel position on the Scrub timeline to its exact epoch timestamp (newer at top). */
fun timelineYToEpochMs(yPx: Float, heightPx: Int, topEpochMs: Long, viewSpanMs: Long): Long {
    val h = heightPx.coerceAtLeast(1).toFloat()
    val frac = (yPx / h).coerceIn(0f, 1f)
    return topEpochMs - (frac * viewSpanMs.coerceAtLeast(1000L)).toLong()
}

/**
 * Resolves the `(startSec, endSec)` clip export range from arbitrary user In/Out markers
 * anywhere on the timeline (works identically on continuous footage and motion clips).
 */
fun computeClipRangeSec(
    currentEpochMs: Long,
    exportStartMs: Long?,
    exportEndMs: Long?,
): Pair<Long, Long> {
    val curSec = (currentEpochMs / 1000L).coerceAtLeast(0L)
    val inSec = exportStartMs?.div(1000L)?.coerceAtLeast(0L)
    val outSec = exportEndMs?.div(1000L)?.coerceAtLeast(0L)
    val (s, e) = when {
        inSec != null && outSec != null -> minOf(inSec, outSec) to maxOf(inSec, outSec)
        inSec != null -> if (curSec >= inSec + 2L) inSec to curSec else inSec to (inSec + 30L)
        outSec != null -> if (curSec <= outSec - 2L) curSec to outSec else (outSec - 30L).coerceAtLeast(0L) to outSec
        else -> (curSec - 15L).coerceAtLeast(0L) to (curSec + 15L)
    }
    return s to maxOf(e, s + 2L)
}

// ---------------------------------------------------------------- Zero-scroll Home console

/** Selects cameras for the non-scrolling Home console (uses user's picks, defaulting to outdoor cameras). */
fun selectHomeConsoleCameras(cameras: List<CameraInfo>, configuredIds: List<String>): List<CameraInfo> {
    if (configuredIds.isNotEmpty()) {
        val byId = cameras.associateBy { it.id }
        val picked = configuredIds.mapNotNull { byId[it] }
        if (picked.isNotEmpty()) return picked
    }
    return cameras.filter { it.isOutdoor }.ifEmpty { cameras.take(4) }
}

/** Picks an optimal column count so all Home console cameras fit on a single screen without scrolling. */
fun homeConsoleGridCols(cameraCount: Int): Int = when {
    cameraCount <= 2 -> 1
    cameraCount <= 6 -> 2
    else -> 3
}

/** Relative size presets for individual cameras on the zero-scroll Home console. */
enum class HomeTileSize(
    val label: String,
    val colWeight: Float,
    val rowWeight: Float,
    val fullWidth: Boolean,
) {
    SMALL("S", 0.72f, 0.78f, false),
    NORMAL("M", 1.0f, 1.0f, false),
    BIG("L", 1.55f, 1.35f, false),
    WIDE("XL", 1.0f, 1.50f, true);

    companion object {
        fun fromStored(name: String?): HomeTileSize =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NORMAL
    }
}

/** Steps a Home console camera size smaller (`delta = -1`) or bigger (`delta = +1`). */
fun stepHomeTileSize(current: HomeTileSize, delta: Int): HomeTileSize {
    val idx = (current.ordinal + delta).coerceIn(0, HomeTileSize.entries.lastIndex)
    return HomeTileSize.entries[idx]
}

data class HomeConsoleRow(
    val items: List<Pair<CameraInfo, HomeTileSize>>,
    val rowWeight: Float,
)

/**
 * Packs ordered Home console cameras and their individual sizes into weighted rows
 * so every camera fits cleanly on one non-scrolling screen while respecting BIG / SMALL / WIDE sizing.
 */
fun packHomeConsoleRows(
    cameras: List<CameraInfo>,
    sizes: Map<String, String>,
): List<HomeConsoleRow> {
    if (cameras.isEmpty()) return emptyList()
    val maxCols = homeConsoleGridCols(cameras.size)
    val rows = mutableListOf<HomeConsoleRow>()
    val current = mutableListOf<Pair<CameraInfo, HomeTileSize>>()

    fun flush() {
        if (current.isEmpty()) return
        val avgWeight = current.map { it.second.rowWeight }.average().toFloat()
        rows.add(HomeConsoleRow(current.toList(), avgWeight))
        current.clear()
    }

    for (cam in cameras) {
        val sz = HomeTileSize.fromStored(sizes[cam.id])
        if (sz.fullWidth) {
            flush()
            rows.add(HomeConsoleRow(listOf(cam to sz), sz.rowWeight))
        } else {
            current.add(cam to sz)
            if (current.size >= maxCols) flush()
        }
    }
    flush()
    return rows
}

/** Reorders [order] by moving [fromId] into the slot currently occupied by [toId]. */
fun moveHomeCamera(order: List<String>, fromId: String, toId: String): List<String> {
    if (fromId == toId) return order
    val fromIdx = order.indexOf(fromId)
    val toIdx = order.indexOf(toId)
    if (fromIdx < 0 || toIdx < 0) return order
    val next = order.toMutableList()
    val item = next.removeAt(fromIdx)
    next.add(toIdx, item)
    return next
}

/** Resolves the Home Assistant `(domain, service)` to lock/unlock or trigger a configured door entity. */
fun doorServiceFor(entityId: String, lock: Boolean): Pair<String, String> {
    val trimmed = entityId.trim()
    val domain = trimmed.substringBefore('.', "lock").lowercase()
    return when (domain) {
        "lock" -> "lock" to if (lock) "lock" else "unlock"
        "button" -> "button" to "press"
        "input_button" -> "input_button" to "press"
        "cover" -> "cover" to if (lock) "close_cover" else "open_cover"
        "script" -> "script" to trimmed.removePrefix("script.")
        else -> domain to if (lock) "turn_off" else "turn_on"
    }
}
