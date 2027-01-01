package io.frigview.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import coil.Coil

class FrigViewApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsRepository.init(this)
        Coil.setImageLoader(NetworkClients.buildImageLoader(this))
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val monitor = NotificationChannel(
            AlertMonitorService.CHANNEL_MONITOR,
            "Background Frigate Monitor",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps Frigate alert monitoring active in the background"
            setShowBadge(false)
        }

        val gentleUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttr = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val gentle = NotificationChannel(
            AlertMonitorService.CHANNEL_ALERTS_GENTLE,
            "Security Approach Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Smart security alerts from your Frigate instances"
            setSound(gentleUri, audioAttr)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 140, 100, 140)
        }

        val soundOnly = NotificationChannel(
            AlertMonitorService.CHANNEL_ALERTS_SOUND,
            "Alerts with sound only",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Security alerts that ring but don't vibrate"
            setSound(gentleUri, audioAttr)
            enableVibration(false)
        }

        val vibrateOnly = NotificationChannel(
            AlertMonitorService.CHANNEL_ALERTS_VIBRATE,
            "Alerts with vibration only",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Security alerts that vibrate but don't ring"
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 140, 100, 140)
        }

        val silent = NotificationChannel(
            AlertMonitorService.CHANNEL_ALERTS_SILENT,
            "Silent Security Alerts",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Visual-only security alerts without sound"
            setSound(null, null)
            enableVibration(false)
        }

        nm.createNotificationChannel(monitor)
        nm.createNotificationChannel(gentle)
        nm.createNotificationChannel(soundOnly)
        nm.createNotificationChannel(vibrateOnly)
        nm.createNotificationChannel(silent)
    }
}
