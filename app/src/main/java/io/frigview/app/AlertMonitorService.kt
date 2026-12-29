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
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import okhttp3.WebSocket

class AlertMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seen = SeenEvents()
    private val alerted = mutableSetOf<String>()
    private var pollJob: Job? = null
    private val monitorSockets = ConcurrentHashMap<String, WebSocket>()
    private val siteBackoffs = ConcurrentHashMap<String, AdaptiveBackoff>()
    private val pendingChecks = ConcurrentHashMap<String, Job>()
    private val bootEpochSec = System.currentTimeMillis() / 1000.0

    override fun onCreate() {
        super.onCreate()
        SettingsRepository.settings.value.pendingAlerts.forEach { a ->
            val key = "${a.siteId}:${a.eventId ?: return@forEach}"
            seen.needsLook(key, a.plate, null)
            seen.markJudged(key)
            alerted.add(key)
        }
        pruneOldThumbs()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_MONITOR_ID, buildMonitorNotification())
        if (pollJob?.isActive != true) pollJob = scope.launch { monitorLoop() }
        if (intent?.action == ACTION_SEND_AGAIN) scope.launch { sendAgain() }
        return START_STICKY
    }

    private fun pruneOldThumbs() {
        scope.launch {
            val cutoff = System.currentTimeMillis() - 7L * 86_400_000L
            runCatching {
                SettingsRepository.alertThumbsDir().listFiles()?.forEach { f ->
                    if (f.lastModified() < cutoff) f.delete()
                }
            }
        }
    }

    /**
     * Event-driven WebSocket monitor: keeps 1 lightweight /ws per monitored site for instant
     * sub-second alert delivery with ~12x fewer HTTP radio wakeups than 5s polling.
     * Falls back to bounded exponential backoff only for unreachable/offline sites.
     */
    private suspend fun monitorLoop() {
        while (currentCoroutineContext().isActive) {
            val s = SettingsRepository.settings.value
            val prefs = s.notifPrefs
            val activeIds = if (prefs.enabled && shouldMonitorNow(s)) {
                s.sites.filter { it.notificationsEnabled && it.hasAnyUrl() }.map { it.id }.toSet()
            } else emptySet()

            // Close sockets for sites no longer monitored or during quiet/snooze windows.
            monitorSockets.keys.filterNot { it in activeIds }.forEach { id ->
                monitorSockets.remove(id)?.close(1000, "idle")
            }

            if (activeIds.isNotEmpty()) {
                for (site in s.sites) {
                    if (site.id !in activeIds) continue
                    ensureMonitorSocket(site)
                    // Gentle 60s safety reconcile catches anything missed across brief socket drops.
                    runCatching { checkSite(site, prefs) }.onFailure { if (it is CancellationException) throw it }
                }
                val anySocketDown = activeIds.any { !monitorSockets.containsKey(it) }
                val waitMs = if (!anySocketDown) {
                    60_000L
                } else {
                    prefs.pollIntervalSecs.coerceIn(10, 60) * 1000L
                }
                delay(waitMs)
            } else {
                // Quiet hours / snoozed / trusted Wi-Fi: sleep cleanly for 30s without touching the radio.
                delay(30_000L)
            }
        }
    }

    private suspend fun ensureMonitorSocket(site: SiteConfig) {
        if (monitorSockets.containsKey(site.id)) return
        FrigateApi.resolveActiveBase(site)
        FrigateApi.ensureLogin(site)
        var ws: WebSocket? = null
        ws = FrigateApi.openLiveSocket(
            site = site,
            onActivity = {},
            onFeature = { _, _, _ -> },
            onEvent = { triggerSiteCheck(site.id) },
            registerForPtz = false,
            onClosed = {
                if (ws != null) monitorSockets.remove(site.id, ws)
                val backoff = siteBackoffs.getOrPut(site.id) { AdaptiveBackoff(10_000L, 60_000L) }
                val wait = backoff.nextDelayMs()
                scope.launch {
                    delay(wait)
                    val cur = SettingsRepository.settings.value
                    val latestSite = cur.siteById(site.id)
                    if (latestSite != null && cur.notifPrefs.enabled && latestSite.notificationsEnabled && shouldMonitorNow(cur)) {
                        ensureMonitorSocket(latestSite)
                    }
                }
            },
        )
        if (ws != null) {
            monitorSockets[site.id] = ws
            siteBackoffs[site.id]?.reset()
        }
    }

    private fun triggerSiteCheck(siteId: String) {
        // Coalesce bursty WS event updates within 450ms into a single fast /api/events check.
        if (pendingChecks[siteId]?.isActive == true) return
        pendingChecks[siteId] = scope.launch {
            delay(450)
            val s = SettingsRepository.settings.value
            val site = s.siteById(siteId) ?: return@launch
            if (s.notifPrefs.enabled && site.notificationsEnabled && shouldMonitorNow(s)) {
                runCatching { checkSite(site, s.notifPrefs) }
            }
        }
    }

    /** The latest alert once more, sound and all, to see that alerts get through. */
    private suspend fun sendAgain() {
        val s = SettingsRepository.settings.value
        val waiting = s.pendingAlerts.maxByOrNull { it.timestampSec }
        val site = s.sites.firstOrNull { it.id == waiting?.siteId } ?: s.activeSite()
        FrigateApi.resolveActiveBase(site)
        val alert = waiting ?: latestEvent(site, s.notifPrefs) ?: return
        val picture = alert.eventId?.let { FrigateApi.fetchBytes(site, FrigateApi.objectSnapshotUrl(site, it)) }?.let(::decode)
            ?: alert.thumbPath?.let { BitmapFactory.decodeFile(it) }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(alert.id.hashCode())
        postAlertNotification(site, alert, picture, s.notifPrefs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) addMovingClip(site, alert, picture, s.notifPrefs)
    }

    /** For when every alert has been dealt with already. */
    private suspend fun latestEvent(site: SiteConfig, prefs: NotificationPrefs): PendingAlert? {
        val cams = if (prefs.outdoorOnly) site.outdoorCameras else emptyList()
        val ev = runCatching { FrigateApi.fetchRecentEvents(site, cams, limit = 15) }.getOrNull()?.maxByOrNull { it.startTime } ?: return null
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

    private fun shouldMonitorNow(s: AppSettings): Boolean {
        val prefs = s.notifPrefs
        val nowSec = System.currentTimeMillis() / 1000L
        if (prefs.snoozeUntilEpochSec > nowSec) return false
        if (prefs.autoMuteOnTrustedWifi && prefs.trustedWifiSsids.isNotEmpty()) {
            val ssid = WifiSsidHelper.currentSsid(this)
            if (ssid != null && prefs.trustedWifiSsids.any { it.equals(ssid, ignoreCase = true) }) {
                return false
            }
        }
        if (!prefs.nightModeOnly) return true
        if (s.securityMode == SecurityMode.NIGHT) return true
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (prefs.nightStartHour > prefs.nightEndHour) {
            hour >= prefs.nightStartHour || hour < prefs.nightEndHour
        } else {
            hour in prefs.nightStartHour until prefs.nightEndHour
        }
    }

    private suspend fun checkSite(site: SiteConfig, prefs: NotificationPrefs) {
        val cams = if (prefs.outdoorOnly && site.outdoorCameras.isNotEmpty()) site.outdoorCameras else emptyList()
        val events = runCatching { FrigateApi.fetchRecentEvents(site, cams, limit = 15) }.getOrDefault(emptyList())

        for (ev in events) {
            if (ev.startTime < bootEpochSec - 8.0) continue
            val key = "${site.id}:${ev.id}"
            if (!seen.needsLook(key, ev.plate, ev.subLabel)) continue
            // Seen before: Frigate has since read a plate or put a name to it, so decide again.
            val isUpdate = seen.isJudged(key)
            val camKey = "${site.id}:${ev.camera}"
            if (prefs.mutedCameras.contains(camKey)) continue
            if (prefs.silenced(camKey, ev.startTime)) continue

            val isPerson = ev.label == "person"
            val isVehicle = ev.label in setOf("car", "truck", "motorcycle")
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
                    description = ev.description,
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

            val thumbBytes = FrigateApi.fetchBytes(site, FrigateApi.thumbnailUrl(site, ev.id))
            // A sharp cut-out of what was seen. Cameras with snapshots turned off only have the thumbnail.
            val picture: Bitmap? = (FrigateApi.fetchBytes(site, FrigateApi.objectSnapshotUrl(site, ev.id))?.let(::decode)) ?: thumbBytes?.let(::decode)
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
                cur.copy(pendingAlerts = (listOf(pending) + cur.pendingAlerts.filterNot { it.id == alertId }).take(80))
            }

            postAlertNotification(site, pending, picture, prefs)
            if (!isUpdate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) scope.launch { addMovingClip(site, pending, picture, prefs) }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    /** Swaps the still for a short moving clip once there is something to show, without making a sound again. */
    private suspend fun addMovingClip(site: SiteConfig, alert: PendingAlert, picture: Bitmap?, prefs: NotificationPrefs) {
        if (System.currentTimeMillis() / 1000L - alert.timestampSec < 60L) delay(CLIP_DELAY_MS)
        // Frigate saves recordings in pieces, so the last seconds can take a little longer to turn up.
        var clip = recordedClip(site, alert)
        if (clip == null) {
            delay(CLIP_DELAY_MS)
            clip = recordedClip(site, alert) ?: previewClip(site, alert) ?: return
        }
        val dir = SettingsRepository.alertThumbsDir()
        dir.listFiles { f -> f.name.startsWith(CLIP_PREFIX) && f.lastModified() < System.currentTimeMillis() - 86_400_000L }?.forEach { it.delete() }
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

        val channelId = if (prefs.gentleSound) CHANNEL_ALERTS_GENTLE else CHANNEL_ALERTS_SILENT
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
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pi)
            .setDeleteIntent(deletePi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)

        fun button(label: String, action: String) =
            builder.addAction(0, label, AlertActionReceiver.intent(this, action, site.id, alert.camera, alert.id))
        // Android shows three. Swiping the notification away already dismisses it via deleteIntent.
        button("Silence", AlertActionReceiver.ACTION_SILENCE_ASK)
        if (site.haToken.isNotBlank() && site.floodlightsEntity.isNotBlank()) button("Lights on", AlertActionReceiver.ACTION_FLOODLIGHTS_ON)
        if (site.haToken.isNotBlank() && site.alarmsEntity.isNotBlank()) button("Sound alarm", AlertActionReceiver.ACTION_ALARMS_ON)

        if (!prefs.vibrate) builder.setVibrate(longArrayOf(0L))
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

    private fun buildMonitorNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("FrigView")
            .setContentText("Watching your cameras")
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        monitorSockets.values.forEach { it.close(1000, "destroyed") }
        monitorSockets.clear()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_MONITOR = "frigview_monitor"
        const val CHANNEL_ALERTS_GENTLE = "frigview_alerts_gentle"
        const val CHANNEL_ALERTS_SILENT = "frigview_alerts_silent"
        const val NOTIF_MONITOR_ID = 1001
        private const val CLIP_DELAY_MS = 12_000L
        private const val CLIP_FRAMES = 10
        private const val CLIP_PREFIX = "clip-"
        const val EXTRA_SITE_ID = "site_id"
        const val EXTRA_SCRUB_CAMERA = "scrub_camera"
        const val EXTRA_SCRUB_TS = "scrub_ts"

        private const val ACTION_SEND_AGAIN = "io.frigview.app.SEND_AGAIN"

        fun sendLastAgain(context: Context) {
            context.startForegroundService(Intent(context, AlertMonitorService::class.java).setAction(ACTION_SEND_AGAIN))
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
