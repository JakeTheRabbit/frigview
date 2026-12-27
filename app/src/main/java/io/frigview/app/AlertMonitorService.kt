package io.frigview.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

class AlertMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seenIds = ConcurrentHashMap.newKeySet<String>()
    private var bootEpochSec = System.currentTimeMillis() / 1000.0

    override fun onCreate() {
        super.onCreate()
        SettingsRepository.settings.value.pendingAlerts
            .mapNotNull { it.eventId }
            .forEach { seenIds.add(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_MONITOR_ID, buildMonitorNotification())
        scope.launch { pollLoop() }
        return START_STICKY
    }

    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            val s = SettingsRepository.settings.value
            val prefs = s.notifPrefs
            if (prefs.enabled && shouldMonitorNow(s)) {
                for (site in s.sites) {
                    if (site.notificationsEnabled && site.hasAnyUrl()) {
                        FrigateApi.resolveActiveBase(site)
                        checkSite(site, prefs)
                    }
                }
            }
            delay(prefs.pollIntervalSecs.coerceIn(3, 60) * 1000L)
        }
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

        val nowSec = System.currentTimeMillis() / 1000L
        for (ev in events) {
            if (ev.startTime < bootEpochSec - 8.0) continue
            val key = "${site.id}:${ev.id}"
            if (!seenIds.add(key)) continue
            val camKey = "${site.id}:${ev.camera}"
            if (prefs.mutedCameras.contains(camKey)) continue
            if ((prefs.snoozedCameras[camKey] ?: 0L) > nowSec) continue

            val isPerson = ev.label == "person"
            val isVehicle = ev.label in setOf("car", "truck", "motorcycle")
            val wants = (isPerson && prefs.peopleEnabled) ||
                (isVehicle && prefs.vehiclesEnabled) ||
                (!isPerson && !isVehicle && prefs.otherObjectsEnabled)
            if (!wants) continue

            val thumbBytes = FrigateApi.fetchBytes(site, FrigateApi.thumbnailUrl(site, ev.id))
            val bmp: Bitmap? = thumbBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            val sig = bmp?.let { computeBitmapSignature(it) }

            var knownMatch: KnownEntityMatch? = null
            if (isVehicle || isPerson) {
                knownMatch = SettingsRepository.matchKnownEntity(
                    siteId = site.id,
                    camera = ev.camera,
                    isPerson = isPerson,
                    plate = ev.plate,
                    subLabel = ev.subLabel,
                    description = ev.description,
                    boxNorm = ev.boxNorm,
                    thumbSig = sig,
                )
                if (knownMatch != null && !knownMatch.notifyOnMatch) {
                    bmp?.recycle()
                    continue
                }
            }

            val alertId = "${site.id}-${ev.id.replace('.', '_')}"
            var thumbPath: String? = null
            if (thumbBytes != null) {
                val dest = File(SettingsRepository.alertThumbsDir(), "$alertId.jpg")
                runCatching { dest.writeBytes(thumbBytes); thumbPath = dest.absolutePath }
            }

            val kindLabel = when {
                knownMatch != null && isPerson -> "KNOWN PERSON (${knownMatch.label})"
                knownMatch != null && isVehicle -> "KNOWN ${ev.label.uppercase()} (${knownMatch.label})"
                isPerson && ev.subLabel != null -> "PERSON (${ev.subLabel})"
                isPerson -> "PERSON ON FOOT"
                isVehicle && ev.plate != null -> "UNKNOWN ${ev.label.uppercase()} (${ev.plate})"
                isVehicle -> "UNKNOWN ${ev.label.uppercase()}"
                else -> ev.label.uppercase()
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
                cur.copy(pendingAlerts = (listOf(pending) + cur.pendingAlerts).take(80))
            }

            postAlertNotification(site, pending, bmp, prefs)
            bmp?.recycle()
        }
    }

    private fun postAlertNotification(
        site: SiteConfig,
        alert: PendingAlert,
        thumb: Bitmap?,
        prefs: NotificationPrefs,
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
        val title = "[${site.name}] ${alert.kindLabel}"
        val body = buildString {
            append(friendlyCameraName(alert.camera))
            if (!alert.description.isNullOrBlank()) {
                append(" — ")
                append(alert.description)
            }
        }

        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)

        if (site.haToken.isNotBlank() && site.floodlightsEntity.isNotBlank()) {
            val lightsPi = PendingIntent.getBroadcast(
                this,
                notifId + 1,
                Intent(this, AlertActionReceiver::class.java).apply {
                    action = AlertActionReceiver.ACTION_FLOODLIGHTS_ON
                    putExtra(AlertActionReceiver.EXTRA_SITE_ID, site.id)
                    putExtra(AlertActionReceiver.EXTRA_ALERT_ID, alert.id)
                    putExtra(AlertActionReceiver.EXTRA_NOTIF_ID, notifId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "Lights ON", lightsPi)
        }
        if (site.haToken.isNotBlank() && site.alarmsEntity.isNotBlank()) {
            val alarmPi = PendingIntent.getBroadcast(
                this,
                notifId + 2,
                Intent(this, AlertActionReceiver::class.java).apply {
                    action = AlertActionReceiver.ACTION_ALARMS_ON
                    putExtra(AlertActionReceiver.EXTRA_SITE_ID, site.id)
                    putExtra(AlertActionReceiver.EXTRA_ALERT_ID, alert.id)
                    putExtra(AlertActionReceiver.EXTRA_NOTIF_ID, notifId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "Alarm ON", alarmPi)
        }
        val dismissPi = PendingIntent.getBroadcast(
            this,
            notifId + 3,
            Intent(this, AlertActionReceiver::class.java).apply {
                action = AlertActionReceiver.ACTION_DISMISS
                putExtra(AlertActionReceiver.EXTRA_SITE_ID, site.id)
                putExtra(AlertActionReceiver.EXTRA_ALERT_ID, alert.id)
                putExtra(AlertActionReceiver.EXTRA_NOTIF_ID, notifId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        builder.addAction(0, "Dismiss", dismissPi)

        if (!prefs.vibrate) builder.setVibrate(longArrayOf(0L))
        if (thumb != null) {
            builder.setLargeIcon(thumb)
            builder.setStyle(
                NotificationCompat.BigPictureStyle()
                    .bigPicture(thumb)
                    .bigLargeIcon(null as Bitmap?)
                    .setSummaryText(body)
            )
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
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("FrigView")
            .setContentText("Monitoring Frigate security alerts")
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_MONITOR = "frigview_monitor"
        const val CHANNEL_ALERTS_GENTLE = "frigview_alerts_gentle"
        const val CHANNEL_ALERTS_SILENT = "frigview_alerts_silent"
        const val NOTIF_MONITOR_ID = 1001
        const val EXTRA_SITE_ID = "site_id"
        const val EXTRA_SCRUB_CAMERA = "scrub_camera"
        const val EXTRA_SCRUB_TS = "scrub_ts"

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
