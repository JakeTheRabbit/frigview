package io.frigview.app

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val alertId = intent.getStringExtra(EXTRA_ALERT_ID)
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, 0)
        val siteId = intent.getStringExtra(EXTRA_SITE_ID) ?: return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsRepository.init(context)
                val site = SettingsRepository.siteConfig(siteId)
                when (action) {
                    ACTION_FLOODLIGHTS_ON -> {
                        if (site.haUrl.isNotBlank() && site.haToken.isNotBlank() && site.floodlightsEntity.isNotBlank()) {
                            HomeAssistantApi.setToggleEntity(site.haUrl, site.haToken, site.floodlightsEntity, true)
                        }
                    }
                    ACTION_ALARMS_ON -> {
                        if (site.haUrl.isNotBlank() && site.haToken.isNotBlank() && site.alarmsEntity.isNotBlank()) {
                            HomeAssistantApi.setToggleEntity(site.haUrl, site.haToken, site.alarmsEntity, true)
                        }
                    }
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
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FLOODLIGHTS_ON = "io.frigview.app.ACTION_FLOODLIGHTS_ON"
        const val ACTION_ALARMS_ON = "io.frigview.app.ACTION_ALARMS_ON"
        const val ACTION_DISMISS = "io.frigview.app.ACTION_DISMISS"
        const val EXTRA_ALERT_ID = "alert_id"
        const val EXTRA_NOTIF_ID = "notif_id"
        const val EXTRA_SITE_ID = "site_id"
    }
}
