package io.frigview.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class FrigViewWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, FrigViewWidgetProvider::class.java))
            updateWidgets(context, mgr, ids)
        }
    }

    private fun updateWidgets(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsRepository.init(context)
                val settings = SettingsRepository.settings.value
                val site = settings.activeSite()
                val cams = if (site.hasAnyUrl()) {
                    FrigateApi.resolveActiveBase(site)
                    FrigateApi.fetchCameras(site)
                } else emptyList()
                val cam = site.outdoorCameras.firstOrNull() ?: cams.firstOrNull()?.id

                val snapBytes = if (cam != null) FrigateApi.fetchBytes(site, FrigateApi.latestSnapshotUrl(site, cam)) else null
                val bmp = snapBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

                val alarmsOn = if (site.hasHaConfigured()) HomeAssistantApi.getBoolean(site, site.alarmsEntity) == true else false
                val lightsOn = if (site.hasHaConfigured()) HomeAssistantApi.getBoolean(site, site.floodlightsEntity) == true else false
                val alertCount = filterAlertsForSite(settings.pendingAlerts, site.id).size

                val openApp = PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val refreshPi = PendingIntent.getBroadcast(
                    context, 1, Intent(context, FrigViewWidgetProvider::class.java).setAction(ACTION_WIDGET_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                for (id in ids) {
                    val rv = RemoteViews(context.packageName, R.layout.frigview_widget)
                    rv.setTextViewText(
                        R.id.widget_title,
                        if (cam != null) friendlyCameraName(cam) else site.name
                    )
                    rv.setTextViewText(R.id.widget_alerts, when (alertCount) { 0 -> "No alerts"; 1 -> "1 alert"; else -> "$alertCount alerts" })
                    rv.setTextViewText(
                        R.id.widget_status,
                        if (!site.hasAnyUrl()) "Tap to connect Frigate"
                        else if (site.hasHaConfigured()) "Siren ${if (alarmsOn) "on" else "off"}, lights ${if (lightsOn) "on" else "off"}"
                        else if (cams.isEmpty()) "Can't reach Frigate" else "${cams.size} cameras"
                    )
                    if (bmp != null) rv.setImageViewBitmap(R.id.widget_image, bmp)
                    rv.setOnClickPendingIntent(R.id.widget_root, openApp)
                    rv.setOnClickPendingIntent(R.id.widget_refresh, refreshPi)
                    mgr.updateAppWidget(id, rv)
                }
                bmp?.recycle()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_REFRESH = "io.frigview.app.WIDGET_REFRESH"
    }
}
