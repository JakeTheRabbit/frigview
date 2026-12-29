package io.frigview.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val alertId = intent.getStringExtra(EXTRA_ALERT_ID)
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, 0)
        val siteId = intent.getStringExtra(EXTRA_SITE_ID) ?: return
        val camera = intent.getStringExtra(EXTRA_CAMERA).orEmpty()

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsRepository.init(context)
                val site = SettingsRepository.siteConfig(siteId)
                when (action) {
                    ACTION_FLOODLIGHTS_ON -> {
                        if (site.hasHaConfigured() && site.floodlightsEntity.isNotBlank()) {
                            HomeAssistantApi.setToggleEntity(site, site.floodlightsEntity, true)
                        }
                    }
                    ACTION_ALARMS_ON -> {
                        if (site.hasHaConfigured() && site.alarmsEntity.isNotBlank()) {
                            HomeAssistantApi.setToggleEntity(site, site.alarmsEntity, true)
                        }
                    }
                    ACTION_SILENCE_ASK -> askHowLong(context, siteId, camera, alertId.orEmpty())
                    ACTION_SILENCE -> silence(context, siteId, camera, alertId.orEmpty(), intent.getIntExtra(EXTRA_MINUTES, 0))
                    ACTION_DISMISS -> {
                        if (!alertId.isNullOrBlank()) {
                            SettingsRepository.update { s ->
                                s.copy(pendingAlerts = s.pendingAlerts.filterNot { it.id == alertId })
                            }
                        }
                        if (notifId != 0) {
                            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                            nm.cancel(notifId)
                        }
                    }
                }
            } finally {
                SettingsRepository.flushPendingSaves()
                pending.finish()
            }
        }
    }

    /** Turns the alert's own buttons into the choices, so the app needn't open. */
    private fun askHowLong(context: Context, siteId: String, camera: String, alertId: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shown = nm.activeNotifications.firstOrNull { it.id == alertId.hashCode() }?.notification ?: return
        val builder = NotificationCompat.Builder(context, shown)
            .clearActions()
            .setOnlyAlertOnce(true)
            .setContentTitle("Silence ${friendlyCameraName(camera)} for how long?")
            .addExtras(Bundle().apply { putBoolean(EXTRA_ANSWERING, true) })
        SILENCE_CHOICES.forEach { (minutes, label) ->
            builder.addAction(0, label, intent(context, ACTION_SILENCE, siteId, camera, alertId, minutes))
        }
        nm.notify(alertId.hashCode(), builder.build())
    }

    private fun silence(context: Context, siteId: String, camera: String, alertId: String, minutes: Int) {
        val now = System.currentTimeMillis()
        SettingsRepository.update { it.copy(notifPrefs = it.notifPrefs.silence("$siteId:$camera", minutes, now / 1000L)) }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (minutes == 0) {
            nm.cancel(alertId.hashCode())
            return
        }
        val until = DateFormat.getTimeFormat(context).format(Date(now + minutes * 60_000L))
        nm.notify(
            alertId.hashCode(),
            NotificationCompat.Builder(context, AlertMonitorService.CHANNEL_ALERTS_SILENT)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("${friendlyCameraName(camera)} is silenced until $until")
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(15_000)
                .addExtras(Bundle().apply { putBoolean(EXTRA_ANSWERING, true) })
                .addAction(0, "Undo", intent(context, ACTION_SILENCE, siteId, camera, alertId, 0))
                .build(),
        )
    }

    companion object {
        const val ACTION_SILENCE_ASK = "io.frigview.app.ACTION_SILENCE_ASK"
        const val ACTION_SILENCE = "io.frigview.app.ACTION_SILENCE"
        const val EXTRA_CAMERA = "camera"
        const val EXTRA_MINUTES = "minutes"
        const val EXTRA_ANSWERING = "answering"
        const val ACTION_FLOODLIGHTS_ON = "io.frigview.app.ACTION_FLOODLIGHTS_ON"
        const val ACTION_ALARMS_ON = "io.frigview.app.ACTION_ALARMS_ON"
        const val ACTION_DISMISS = "io.frigview.app.ACTION_DISMISS"
        const val EXTRA_ALERT_ID = "alert_id"
        const val EXTRA_NOTIF_ID = "notif_id"
        const val EXTRA_SITE_ID = "site_id"

        fun intent(context: Context, action: String, siteId: String, camera: String, alertId: String, minutes: Int = 0, tag: String = "act"): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, AlertActionReceiver::class.java).apply {
                    this.action = action
                    // Android tells pending intents apart by this, not by the extras.
                    data = Uri.fromParts("frigview", "$alertId/$minutes/$tag", null)
                    putExtra(EXTRA_SITE_ID, siteId)
                    putExtra(EXTRA_CAMERA, camera)
                    putExtra(EXTRA_ALERT_ID, alertId)
                    putExtra(EXTRA_NOTIF_ID, alertId.hashCode())
                    putExtra(EXTRA_MINUTES, minutes)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
