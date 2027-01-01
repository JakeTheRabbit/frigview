package io.frigview.app

import kotlin.math.ceil
import kotlin.math.floor

/** What to alert on and when. No Android in here, so plain JVM tests can cover it. */

/** Frigate can take a while to list an event, or to read its plate, so the last while is always looked at again. */
private const val LOOK_BACK_SEC = 600.0

/** After a long time without a connection, older events than this are left to the Review tab. */
const val MAX_CATCH_UP_SEC = 6 * 3600.0

private const val PAGE = 100
private const val MAX_PAGES = 10

/**
 * Every event since [progress], oldest first, however many pages that takes. Null if Frigate stopped
 * answering on the way: then nothing counts as looked at, and the next check starts from the same place.
 */
suspend fun eventsSince(
    progress: AlertProgress,
    nowSec: Double,
    fetchPage: suspend (afterSec: Long, beforeSec: Long?, limit: Int) -> List<FrigateEvent>?,
): List<FrigateEvent>? {
    val after = floor(maxOf(progress.until - LOOK_BACK_SEC, nowSec - MAX_CATCH_UP_SEC)).toLong().coerceAtLeast(0L)
    val found = LinkedHashMap<String, FrigateEvent>()
    var before: Long? = null
    for (page in 1..MAX_PAGES) {
        val events = fetchPage(after, before, PAGE) ?: return null
        val new = events.filter { it.id !in found }
        new.associateByTo(found) { it.id }
        if (events.size < PAGE || new.isEmpty()) break
        // Newest first. Rounded up, so events in the same second aren't skipped.
        before = ceil(events.minOf { it.startTime }).toLong()
    }
    return found.values.sortedBy { it.startTime }
}

/** Where to go on from once [events] have been dealt with. Uses Frigate's clock, which may differ from the phone's. */
fun AlertProgress.after(events: List<FrigateEvent>): AlertProgress {
    val until = maxOf(until, events.maxOfOrNull { it.startTime } ?: 0.0)
    val handled = events.filter { it.startTime > until - LOOK_BACK_SEC }.map { it.id }
    // Ones that Frigate deleted in the meantime can go.
    return AlertProgress(until, handled)
}

/** Whether alerts are wanted for something that happened at [atSec], when it was [hour] o'clock. */
fun AppSettings.alertsWantedAt(atSec: Double, hour: Int): Boolean {
    if (atSec < notifPrefs.snoozeUntilEpochSec) return false
    if (!notifPrefs.nightModeOnly || securityMode == SecurityMode.NIGHT) return true
    val start = notifPrefs.nightStartHour
    val end = notifPrefs.nightEndHour
    return if (start > end) hour >= start || hour < end else hour in start until end
}

/** Whether alerts were wanted at any time since [fromSec], so that a lost connection doesn't swallow the end of the night. */
fun AppSettings.alertsWantedSince(fromSec: Double, nowSec: Double, hourAt: (Double) -> Int): Boolean {
    val from = maxOf(fromSec, nowSec - MAX_CATCH_UP_SEC)
    return generateSequence(nowSec) { it - 600.0 }.takeWhile { it > from }.plus(from).any { alertsWantedAt(it, hourAt(it)) }
}

/**
 * The newest alert that can be shown again, with the server it came from. One whose server was removed
 * can't be: its buttons would work the lights and siren somewhere else.
 */
fun AppSettings.alertToReplay(): Pair<SiteConfig, PendingAlert>? =
    pendingAlerts.sortedByDescending { it.timestampSec }.firstNotNullOfOrNull { a -> siteById(a.siteId)?.let { it to a } }

/** Moving pictures for a notification are kept next to the stills, under this and the alert's ID. */
const val CLIP_PREFIX = "clip-"

/**
 * Which alert pictures can go, given how old each file is in milliseconds. A picture is saved a moment
 * before its alert is, so recent ones stay, unless their server is gone.
 */
fun leftoverPictures(ages: Map<String, Long>, s: AppSettings): Set<String> {
    val used = s.pendingAlerts.flatMap { listOf("${it.id}.jpg", "$CLIP_PREFIX${it.id}") }.toSet()
    return ages.filter { (name, age) ->
        val ofAServer = s.sites.any { name.removePrefix(CLIP_PREFIX).startsWith("${it.id}-") }
        age > 7 * 86_400_000L || !ofAServer || (name !in used && age > 600_000L)
    }.keys
}

/** Android takes sound and vibration from the channel, so there is one for each combination. */
fun alertChannel(sound: Boolean, vibrate: Boolean): String = when {
    sound && vibrate -> AlertMonitorService.CHANNEL_ALERTS_GENTLE
    sound -> AlertMonitorService.CHANNEL_ALERTS_SOUND
    vibrate -> AlertMonitorService.CHANNEL_ALERTS_VIBRATE
    else -> AlertMonitorService.CHANNEL_ALERTS_SILENT
}

/** When a connection that keeps failing may be tried again. */
class Retry(initialMs: Long, maxMs: Long, private val nowMs: () -> Long) {
    private val backoff = AdaptiveBackoff(initialMs, maxMs)
    private var nextAt = 0L
    private var goodSince: Long? = null

    @Synchronized
    fun due(): Boolean = nowMs() >= nextAt

    @Synchronized
    fun worked() {
        if (goodSince == null) goodSince = nowMs()
    }

    /**
     * Returns how many milliseconds to wait. Only something that held for a minute counts as working.
     * Opening and dropping at once doesn't.
     */
    @Synchronized
    fun failed(): Long {
        if (goodSince?.let { nowMs() - it >= 60_000L } == true) backoff.reset()
        goodSince = null
        val wait = backoff.nextDelayMs()
        nextAt = nowMs() + wait
        return wait
    }
}
