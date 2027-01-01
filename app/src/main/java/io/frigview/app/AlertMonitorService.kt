package io.frigview.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.WebSocket

class AlertMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seen = SeenEvents()
    private val alerted = mutableSetOf<String>()
    private var pollJob: Job? = null
    private class Open(val site: SiteConfig, val socket: WebSocket)

    private val monitorSockets = ConcurrentHashMap<String, Open>()
    private val socketRetries = ConcurrentHashMap<String, Retry>()
    private val siteRetries = ConcurrentHashMap<String, Retry>()
    private val waitingChecks = ConcurrentHashMap.newKeySet<String>()
    private val checkLocks = ConcurrentHashMap<String, Mutex>()

    /** When each server last answered. Not saved: after a restart one extra look does no harm. */
    private val lastChecked = ConcurrentHashMap<String, Double>()

    /** What stops a server from alerting, in words for the user. */
    private val troubles = ConcurrentHashMap<String, String>()
    private var shownStatus = ""

    /** Alerts from before a restart are not news. */
    private fun rememberHandled() {
        SettingsRepository.settings.value.pendingAlerts.forEach { a ->
            val key = "${a.siteId}:${a.eventId ?: return@forEach}"
            seen.remember(key, a.plate, judged = true)
            alerted.add(key)
        }
        SettingsRepository.settings.value.alertProgress.forEach { (siteId, progress) ->
            progress.recent.forEach { seen.remember("$siteId:$it", null, judged = false) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_MONITOR_ID, buildMonitorNotification(shownStatus.ifEmpty { WATCHING }))
        if (pollJob?.isActive != true) pollJob = scope.launch { monitorLoop() }
        if (intent?.action == ACTION_SEND_AGAIN) scope.launch { sendAgain() }
        return START_STICKY
    }

    /**
     * Event-driven WebSocket monitor: keeps 1 lightweight /ws per monitored site for instant
     * sub-second alert delivery with ~12x fewer HTTP radio wakeups than 5s polling.
     * Servers that can't be reached are tried less and less often, up to once a minute.
     */
    private suspend fun monitorLoop() {
        while (!SettingsRepository.unlock()) {
            showStatus(CANT_UNLOCK)
            delay(15_000)
        }
        rememberHandled()
        var tidiedAt = 0L
        while (currentCoroutineContext().isActive) {
            if (tidiedAt == 0L || SystemClock.elapsedRealtime() - tidiedAt > 3_600_000L) {
                tidiedAt = SystemClock.elapsedRealtime()
                runCatching { SettingsRepository.tidyAlertPictures() }
            }
            val s = SettingsRepository.settings.value
            val active = if (!s.notifPrefs.enabled) emptyList() else s.sites.filter {
                it.notificationsEnabled && it.hasAnyUrl() && s.alertsWantedSince(lastChecked[it.id] ?: 0.0, nowSec()) { at -> hourAt((at * 1000).toLong()) }
            }

            // Close sockets for sites no longer monitored, changed in Settings, or during quiet/snooze windows.
            monitorSockets.forEach { (id, open) ->
                if (open.site !in active && monitorSockets.remove(id, open)) open.socket.close(1000, "idle")
            }
            troubles.keys.retainAll(active.map { it.id }.toSet())

            for (site in active) {
                val retry = siteRetries.getOrPut(site.id) { Retry(10_000L, 60_000L, SystemClock::elapsedRealtime) }
                if (!retry.due()) continue
                // Gentle 60s safety reconcile catches anything missed across brief socket drops.
                val answered = try {
                    checkSite(site.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (answered) {
                    retry.worked()
                    ensureMonitorSocket(site)
                } else {
                    retry.failed()
                    troubles[site.id] = "Can't reach ${site.name}, so it can't alert you"
                }
            }
            showStatus(if (active.isEmpty()) "Quiet for now" else active.firstNotNullOfOrNull { troubles[it.id] } ?: WATCHING)
            delay(
                when {
                    // Quiet hours or snoozed: sleep cleanly for 30s without touching the radio.
                    active.isEmpty() -> 30_000L
                    active.all { monitorSockets.containsKey(it.id) } -> 60_000L
                    else -> s.notifPrefs.pollIntervalSecs.coerceIn(10, 60) * 1000L
                }
            )
        }
    }

    private fun nowSec() = System.currentTimeMillis() / 1000.0

    private fun wantedNow(s: AppSettings) = s.alertsWantedAt(nowSec(), hourAt(System.currentTimeMillis()))

    private fun hourAt(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.HOUR_OF_DAY)

    private fun showStatus(text: String) {
        if (text == shownStatus) return
        shownStatus = text
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_MONITOR_ID, buildMonitorNotification(text))
    }

    /** Only called from [monitorLoop], so there is never a second one for the same site. */
    private suspend fun ensureMonitorSocket(site: SiteConfig) {
        val retry = socketRetries.getOrPut(site.id) { Retry(10_000L, 60_000L, SystemClock::elapsedRealtime) }
        if (monitorSockets.containsKey(site.id) || !retry.due()) return
        FrigateApi.resolveActiveBase(site)
        FrigateApi.ensureLogin(site)
        val dropped = AtomicBoolean(false)
        val ws = FrigateApi.openLiveSocket(
            site = site,
            onActivity = {},
            onFeature = { _, _, _ -> },
            onEvent = { triggerSiteCheck(site.id) },
            registerForPtz = false,
            onOpened = {
                retry.worked()
                triggerSiteCheck(site.id)
            },
            onClosed = {
                dropped.set(true)
                retry.failed()
                monitorSockets.computeIfPresent(site.id) { _, open -> open.takeIf { it.site != site } }
            },
        ) ?: return
        val open = Open(site, ws)
        monitorSockets[site.id] = open
        if (dropped.get()) monitorSockets.remove(site.id, open)
    }

    /** Several messages in a row become one check. One that comes in while a check runs gets a new check after it. */
    private fun triggerSiteCheck(siteId: String) {
        if (!waitingChecks.add(siteId)) return
        scope.launch {
            delay(450)
            waitingChecks.remove(siteId)
            val s = SettingsRepository.settings.value
            val site = s.siteById(siteId) ?: return@launch
            if (s.notifPrefs.enabled && site.notificationsEnabled && wantedNow(s)) {
                runCatching { checkSite(siteId) }
            }
        }
    }

    /** The latest alert once more, sound and all, to see that alerts get through. */
    private suspend fun sendAgain() {
        val s = SettingsRepository.settings.value
        val waiting = s.alertToReplay()
        val site = waiting?.first ?: s.activeSite()
        FrigateApi.resolveActiveBase(site)
        val alert = waiting?.second ?: latestEvent(site, s.notifPrefs) ?: return
        val picture = alert.eventId?.let { FrigateApi.fetchBytes(site, FrigateApi.objectSnapshotUrl(site, it)) }?.let(::decode)
            ?: alert.thumbPath?.let { BitmapFactory.decodeFile(it) }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(alert.id.hashCode())
        postAlertNotification(site, alert, picture, s.notifPrefs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) addMovingClip(site, alert, picture, s.notifPrefs)
    }

    /** For when every alert has been dealt with already. */
    private suspend fun latestEvent(site: SiteConfig, prefs: NotificationPrefs): PendingAlert? {
        val cams = if (prefs.outdoorOnly) FrigateApi.outdoorCameras(site)?.ifEmpty { null } ?: return null else emptyList()
        val ev = FrigateApi.fetchRecentEvents(site, cams, limit = 15).maxByOrNull { it.startTime } ?: return null
        return PendingAlert(
            id = "${site.id}-${ev.id.replace('.', '_')}",
            siteId = site.id,
            siteName = site.name,
            camera = ev.camera,
            kindLabel = ev.label.replace('_', ' ').replaceFirstChar { it.uppercase() },
            isPerson = ev.label == "person",
            timestampSec = ev.startTime.toLong(),
            eventId = ev.id,
        )
    }

    /** Looks at everything new at one site. False if Frigate didn't answer. */
    private suspend fun checkSite(siteId: String): Boolean = checkLocks.getOrPut(siteId) { Mutex() }.withLock {
        val s = SettingsRepository.settings.value
        val site = s.siteById(siteId) ?: return@withLock true
        val prefs = s.notifPrefs
        val cams = if (prefs.outdoorOnly) FrigateApi.outdoorCameras(site) ?: return@withLock false else emptyList()
        if (prefs.outdoorOnly && cams.isEmpty()) {
            troubles[siteId] = "No alerts from ${site.name}: choose its outdoor cameras in Settings"
            return@withLock true
        }
        val asOf = nowSec()
        val was = s.alertProgress[siteId]
        suspend fun since(progress: AlertProgress) = eventsSince(progress, asOf) { after, before, limit ->
            FrigateApi.searchEventsOrNull(site, cams, afterSec = after, beforeSec = before, limit = limit)
        }
        if (was == null || was.startedAt != null) {
            // Just switched on. What happened before that is not news.
            val start = was?.startedAt ?: asOf
            val latest = FrigateApi.searchEventsOrNull(site, cams, limit = 100) ?: return@withLock false
            val new = if (latest.none { it.startTime >= start }) emptyList()
            else (since(AlertProgress(start)) ?: return@withLock false).filter { it.startTime >= start }
            troubles.remove(siteId)
            latest.filter { it.startTime < start }.forEach { seen.needsLook("$siteId:${it.id}", it.plate, it.subLabel) }
            alertOn(site, prefs, new)
            saveProgress(siteId, was, AlertProgress(0.0).after((latest + new).distinctBy { it.id }))
        } else {
            val events = since(was) ?: return@withLock false
            troubles.remove(siteId)
            alertOn(site, prefs, events)
            saveProgress(siteId, was, was.after(events))
        }
        lastChecked[siteId] = asOf
        true
    }

    /** Unless the settings were changed during the check, which starts the counting again. */
    private fun saveProgress(siteId: String, was: AlertProgress?, now: AlertProgress) {
        SettingsRepository.update {
            if (it.siteById(siteId) == null || it.alertProgress[siteId] != was) it
            else it.copy(alertProgress = it.alertProgress + (siteId to now))
        }
    }

    private suspend fun alertOn(site: SiteConfig, prefs: NotificationPrefs, events: List<FrigateEvent>) {
        class News(val ev: FrigateEvent, val known: KnownEntityMatch?, val isUpdate: Boolean)

        val news = mutableListOf<News>()
        for (ev in events) {
            val key = "${site.id}:${ev.id}"
            if (!seen.needsLook(key, ev.plate, ev.subLabel)) continue
            // Seen before: Frigate has since read a plate or put a name to it, so decide again.
            val isUpdate = seen.isJudged(key)
            val camKey = "${site.id}:${ev.camera}"
            if (prefs.mutedCameras.contains(camKey)) continue
            if (prefs.silenced(camKey, ev.startTime)) continue
            if (!SettingsRepository.settings.value.alertsWantedAt(ev.startTime, hourAt((ev.startTime * 1000).toLong()))) continue

            val isPerson = ev.label == "person"
            val isVehicle = ev.label in VEHICLES
            val wants = (isPerson && prefs.peopleEnabled) ||
                (isVehicle && prefs.vehiclesEnabled) ||
                (!isPerson && !isVehicle && prefs.otherObjectsEnabled)
            if (!wants) continue
            seen.markJudged(key)

            val alertId = "${site.id}-${ev.id.replace('.', '_')}"
            val existing = SettingsRepository.settings.value.pendingAlerts.any { it.id == alertId }

            val knownMatch = if (isVehicle || isPerson) {
                matchKnownEntity(
                    s = SettingsRepository.settings.value,
                    siteId = site.id,
                    camera = ev.camera,
                    isPerson = isPerson,
                    plate = ev.plate,
                    subLabel = ev.subLabel,
                    boxNorm = ev.boxNorm,
                )
            } else null
            if (knownMatch != null && !knownMatch.notifyOnMatch) {
                alerted.remove(key)
                if (existing) {
                    SettingsRepository.update { cur -> cur.copy(pendingAlerts = cur.pendingAlerts.filterNot { it.id == alertId }) }
                    (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(alertId.hashCode())
                }
                continue
            }
            // The user already dismissed this one, so a late plate must not bring it back.
            if (isUpdate && key in alerted && !existing) continue
            alerted.add(key)
            news += News(ev, knownMatch, isUpdate)
        }

        news.forEachIndexed { i, n ->
            val ev = n.ev
            val knownMatch = n.known
            val alertId = "${site.id}-${ev.id.replace('.', '_')}"
            val isPerson = ev.label == "person"
            val isVehicle = ev.label in VEHICLES
            // After a long break only the latest ones ring. The rest go straight to the Review tab.
            val rings = n.isUpdate || i >= news.size - MAX_AT_ONCE

            val thumbBytes = FrigateApi.fetchBytes(site, FrigateApi.thumbnailUrl(site, ev.id))
            // A sharp cut-out of what was seen. Cameras with snapshots turned off only have the thumbnail.
            val picture: Bitmap? = if (!rings) null else (FrigateApi.fetchBytes(site, FrigateApi.objectSnapshotUrl(site, ev.id))?.let(::decode)) ?: thumbBytes?.let(::decode)
            var thumbPath: String? = null
            if (thumbBytes != null) {
                val dest = File(SettingsRepository.alertThumbsDir(), "$alertId.jpg")
                runCatching { dest.writeBytes(thumbBytes); thumbPath = dest.absolutePath }
            }

            val thing = ev.label.replace('_', ' ').replaceFirstChar { it.uppercase() }
            val kindLabel = when {
                knownMatch != null && isPerson -> knownMatch.label
                knownMatch != null && isVehicle -> "$thing: ${knownMatch.label}"
                isPerson && ev.subLabel != null -> ev.subLabel
                isPerson -> "Person"
                isVehicle && ev.plate != null -> "Unknown ${ev.label}, plate ${ev.plate}"
                isVehicle -> "Unknown ${ev.label}"
                else -> thing
            }

            val pending = PendingAlert(
                id = alertId,
                siteId = site.id,
                siteName = site.name,
                camera = ev.camera,
                kindLabel = kindLabel,
                isPerson = isPerson,
                plate = ev.plate,
                description = ev.description,
                timestampSec = ev.startTime.toLong(),
                eventId = ev.id,
                boxNorm = ev.boxNorm,
                thumbPath = thumbPath,
                endTimeSec = ev.endTime?.toLong(),
            )

            SettingsRepository.update { cur ->
                // The server may have been removed in the meantime.
                if (cur.siteById(site.id) == null) cur
                else cur.copy(pendingAlerts = (listOf(pending) + cur.pendingAlerts.filterNot { it.id == alertId }).take(80))
            }

            if (!rings || SettingsRepository.settings.value.siteById(site.id) == null) return@forEachIndexed
            postAlertNotification(site, pending, picture, prefs)
            if (!n.isUpdate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) scope.launch { addMovingClip(site, pending, picture, prefs) }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    /** Swaps the still for a short moving clip once there is something to show, without making a sound again. */
    private suspend fun addMovingClip(site: SiteConfig, alert: PendingAlert, picture: Bitmap?, prefs: NotificationPrefs) {
        if (SettingsRepository.settings.value.biometricLockEnabled) return
        if (System.currentTimeMillis() / 1000L - alert.timestampSec < 60L) delay(CLIP_DELAY_MS)
        // Frigate saves recordings in pieces, so the last seconds can take a little longer to turn up.
        var clip = recordedClip(site, alert)
        if (clip == null) {
            delay(CLIP_DELAY_MS)
            clip = recordedClip(site, alert) ?: previewClip(site, alert) ?: return
        }
        val dir = SettingsRepository.alertThumbsDir()
        val file = File(dir, "$CLIP_PREFIX${alert.id}")
        file.writeBytes(clip)
        // Gone, or showing the choice of how long to silence: leave it be.
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shown = nm.activeNotifications.firstOrNull { it.id == alert.id.hashCode() } ?: return
        if (shown.notification.extras.getBoolean(AlertActionReceiver.EXTRA_ANSWERING)) return
        // It may have gained a plate or a name since.
        val latest = SettingsRepository.settings.value.pendingAlerts.firstOrNull { it.id == alert.id } ?: alert
        postAlertNotification(site, latest, picture, prefs, FileProvider.getUriForFile(this, "$packageName.fileprovider", file))
    }

    /** Sharp stills from the recording, put together as one moving picture. */
    private suspend fun recordedClip(site: SiteConfig, alert: PendingAlert): ByteArray? {
        val frames = mutableListOf<ByteArray>()
        var size = 0 to 0
        for (i in 0 until CLIP_FRAMES) {
            val still = FrigateApi.fetchBytes(site, FrigateApi.recordedFrameUrl(site, alert.camera, alert.timestampSec + i * 0.6))?.let(::decode) ?: continue
            if (frames.isEmpty()) size = still.width to still.height
            if (still.width to still.height == size) {
                val out = ByteArrayOutputStream()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) still.compress(Bitmap.CompressFormat.WEBP_LOSSY, 70, out)
                webpPicture(out.toByteArray())?.let { frames += it }
            }
            still.recycle()
        }
        return if (frames.size < CLIP_FRAMES / 2) null else animatedWebp(frames, size.first, size.second, frameMs = 400)
    }

    /** Small and grainy, but there even when the camera isn't recording. */
    private suspend fun previewClip(site: SiteConfig, alert: PendingAlert): ByteArray? =
        FrigateApi.fetchBytes(site, FrigateApi.previewGifUrl(site, alert.camera, alert.timestampSec - 3, alert.timestampSec + 12))?.takeIf { decode(it) != null }

    private fun postAlertNotification(
        site: SiteConfig,
        alert: PendingAlert,
        picture: Bitmap?,
        prefs: NotificationPrefs,
        clip: Uri? = null,
    ) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_SITE_ID, site.id)
            putExtra(EXTRA_SCRUB_CAMERA, alert.camera)
            putExtra(EXTRA_SCRUB_TS, alert.timestampSec)
        }
        val notifId = alert.id.hashCode()
        val pi = PendingIntent.getActivity(
            this,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val channelId = alertChannel(prefs.gentleSound, prefs.vibrate)
        // With the app lock on, a notification gives away no more than that something was seen.
        val locked = SettingsRepository.settings.value.biometricLockEnabled
        val discreet = when {
            alert.isPerson -> "Person seen"
            alert.kindLabel.contains(Regex("car|truck|motorcycle", RegexOption.IGNORE_CASE)) -> "Vehicle seen"
            else -> "Something seen"
        }
        val title = "${alert.kindLabel} at ${friendlyCameraName(alert.camera)}"
        val body = buildString {
            append(site.name)
            if (!alert.description.isNullOrBlank()) {
                append(". ")
                append(alert.description)
            }
        }

        val deletePi = AlertActionReceiver.intent(this, AlertActionReceiver.ACTION_DISMISS, site.id, alert.camera, alert.id, tag = "del")
        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (locked) discreet else title)
            .setContentText(if (locked) "Unlock FrigView to see it" else body)
            .setContentIntent(pi)
            .setDeleteIntent(deletePi)
            // For lock screens set to hide sensitive content.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(this, channelId).setSmallIcon(R.drawable.ic_notification).setContentTitle(discreet).setContentText("Unlock to see it").build()
            )
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)

        fun button(label: String, action: String, unlockFirst: Boolean = false) = builder.addAction(
            NotificationCompat.Action.Builder(0, label, AlertActionReceiver.intent(this, action, site.id, alert.camera, alert.id))
                .setAuthenticationRequired(unlockFirst)
                .build()
        )
        // Android shows three. Swiping the notification away already dismisses it via deleteIntent.
        button("Silence", AlertActionReceiver.ACTION_SILENCE_ASK, unlockFirst = locked)
        // The app lock covers these too, so with it on they are only in the app.
        if (!locked && site.haToken.isNotBlank()) {
            if (site.floodlightsEntity.isNotBlank()) button("Lights on", AlertActionReceiver.ACTION_FLOODLIGHTS_ON, unlockFirst = true)
            if (site.alarmsEntity.isNotBlank()) button("Sound alarm", AlertActionReceiver.ACTION_ALARMS_ON, unlockFirst = true)
        }
        if (locked) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(notifId, builder.build())
            return
        }

        if (picture != null) builder.setLargeIcon(picture)
        val big = NotificationCompat.BigPictureStyle().setSummaryText(body)
        if (clip != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setStyle(big.bigPicture(Icon.createWithContentUri(clip)))
        } else if (picture != null) {
            builder.setStyle(big.bigPicture(picture).bigLargeIcon(null as Bitmap?))
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notifId, builder.build())
    }

    private fun buildMonitorNotification(status: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("FrigView")
            .setContentText(status)
            .setStyle(NotificationCompat.BigTextStyle().bigText(status))
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        val open = monitorSockets.values.toList()
        monitorSockets.clear()
        open.forEach { it.socket.close(1000, "destroyed") }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_MONITOR = "frigview_monitor"
        const val CHANNEL_ALERTS_GENTLE = "frigview_alerts_gentle"
        const val CHANNEL_ALERTS_SOUND = "frigview_alerts_sound"
        const val CHANNEL_ALERTS_VIBRATE = "frigview_alerts_vibrate"
        const val CHANNEL_ALERTS_SILENT = "frigview_alerts_silent"
        const val NOTIF_MONITOR_ID = 1001
        private const val WATCHING = "Watching your cameras"
        const val CANT_UNLOCK = "FrigView can't unlock its settings, so it isn't watching. Open FrigView."
        private const val MAX_AT_ONCE = 6
        private val VEHICLES = setOf("car", "truck", "motorcycle")
        private const val CLIP_DELAY_MS = 12_000L
        private const val CLIP_FRAMES = 10
        const val EXTRA_SITE_ID = "site_id"
        const val EXTRA_SCRUB_CAMERA = "scrub_camera"
        const val EXTRA_SCRUB_TS = "scrub_ts"

        private const val ACTION_SEND_AGAIN = "io.frigview.app.SEND_AGAIN"

        fun sendLastAgain(context: Context) {
            context.startForegroundService(Intent(context, AlertMonitorService::class.java).setAction(ACTION_SEND_AGAIN))
        }

        /** Alerts already on show would otherwise keep their pictures and buttons after app lock is switched on. */
        fun cancelShownAlerts(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.activeNotifications.filter { it.id != NOTIF_MONITOR_ID }.forEach { nm.cancel(it.id) }
        }

        /** Why alerts wouldn't be seen although they are switched on, or null when they would. */
        fun blockedReason(context: Context, prefs: NotificationPrefs): String? {
            val nm = NotificationManagerCompat.from(context)
            if (!nm.areNotificationsEnabled()) return "Android is blocking FrigView's notifications, so you won't see any alerts."
            val channel = nm.getNotificationChannelCompat(alertChannel(prefs.gentleSound, prefs.vibrate))
            return if (channel?.importance == NotificationManagerCompat.IMPORTANCE_NONE) {
                "\"${channel.name}\" is turned off in Android's settings, so you won't see any alerts."
            } else null
        }

        fun syncRunning(context: Context, enabled: Boolean) {
            val intent = Intent(context, AlertMonitorService::class.java)
            if (enabled) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            } else {
                context.stopService(intent)
            }
        }
    }
}
