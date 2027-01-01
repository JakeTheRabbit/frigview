package io.frigview.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Starts alert monitoring again after the phone restarts or the app updates. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsRepository.init(context)
                // Right after a restart the key store may need a moment.
                var tries = 1
                while (!SettingsRepository.unlock() && tries++ < 4) delay(1_500)
                if (!SettingsRepository.unlock()) AlertActionReceiver.tell(context, AlertMonitorService.CANT_UNLOCK)
                else if (SettingsRepository.settings.value.notifPrefs.enabled) AlertMonitorService.syncRunning(context, true)
            } catch (_: IllegalStateException) {
                // Android sometimes refuses to start a service from the background.
                AlertActionReceiver.tell(context, "FrigView couldn't start watching your cameras. Open FrigView.")
            } finally {
                pending.finish()
            }
        }
    }
}
