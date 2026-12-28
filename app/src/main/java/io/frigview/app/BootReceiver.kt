package io.frigview.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts alert monitoring again after the phone restarts or the app updates. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (SettingsRepository.settings.value.notifPrefs.enabled) AlertMonitorService.syncRunning(context, true)
    }
}
