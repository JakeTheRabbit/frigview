package io.frigview.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date

class FrigViewWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = updateInTime(context)

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) updateInTime(context)
    }

    private fun updateInTime(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                update(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_REFRESH = "io.frigview.app.WIDGET_REFRESH"

        /** Android stops a receiver that takes over ten seconds. */
        private const val TIME_LIMIT_MS = 8_000L

        fun refresh(context: Context) {
            CoroutineScope(Dispatchers.IO).launch { update(context) }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private fun <T> Deferred<T>.ifDone(): T? = if (isCompleted && !isCancelled) getCompleted() else null

        private suspend fun update(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, FrigViewWidgetProvider::class.java))
            if (ids.isEmpty()) return
            SettingsRepository.init(context)
            val readable = SettingsRepository.unlock()
            val settings = SettingsRepository.settings.value
            val site = settings.activeSite()

            val rv = RemoteViews(context.packageName, R.layout.frigview_widget)
            rv.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            rv.setOnClickPendingIntent(
                R.id.widget_refresh,
                PendingIntent.getBroadcast(
                    context, 1, Intent(context, FrigViewWidgetProvider::class.java).setAction(ACTION_WIDGET_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            // Replaces the picture from last time, which would otherwise stay.
            rv.setImageViewResource(R.id.widget_image, android.R.color.transparent)

            // Anyone holding the phone can see the home screen, so app lock covers the widget too.
            if (!readable || settings.biometricLockEnabled || !site.hasAnyUrl()) {
                rv.setTextViewText(R.id.widget_title, "FrigView")
                rv.setTextViewText(R.id.widget_alerts, if (!readable) "Not watching" else if (settings.biometricLockEnabled) "Locked" else "No server")
                rv.setTextViewText(R.id.widget_status, if (!readable) "Tap to open FrigView" else if (settings.biometricLockEnabled) "Tap to unlock" else "Tap to connect Frigate")
                mgr.updateAppWidget(ids, rv)
                return
            }

            // In a scope of its own, so an address that hangs can't hold up the rest past the time limit.
            val work = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val camera = work.async {
                FrigateApi.resolveActiveBase(site)
                site.outdoorCameras.firstOrNull() ?: FrigateApi.fetchCameras(site).firstOrNull()?.id
            }
            val picture = work.async {
                camera.await()?.let { FrigateApi.fetchBytes(site, FrigateApi.latestSnapshotUrl(site, it, height = 360)) }
                    ?.let { decodeSmall(it, 640) }
            }
            val homeAssistant = work.async { HomeAssistantApi.resolveActiveHaBase(site) }
            val siren = work.async { homeAssistant.await(); HomeAssistantApi.getBoolean(site, site.alarmsEntity) }
            val lights = work.async { homeAssistant.await(); HomeAssistantApi.getBoolean(site, site.floodlightsEntity) }
            withTimeoutOrNull(TIME_LIMIT_MS) { joinAll(picture, siren, lights) }

            val alerts = filterAlertsForSite(settings.pendingAlerts, site.id).size
            rv.setTextViewText(R.id.widget_title, camera.ifDone()?.let(::friendlyCameraName) ?: site.name)
            rv.setTextViewText(R.id.widget_alerts, when (alerts) { 0 -> "No alerts"; 1 -> "1 alert"; else -> "$alerts alerts" })
            val bmp = picture.ifDone()
            if (bmp != null) rv.setImageViewBitmap(R.id.widget_image, bmp)
            val at = DateFormat.getTimeFormat(context).format(Date())
            rv.setTextViewText(R.id.widget_status, widgetStatus(bmp != null, site.hasHaConfigured(), siren.ifDone(), lights.ifDone(), at))
            work.cancel()
            mgr.updateAppWidget(ids, rv)
        }
    }
}

/** A siren that couldn't be checked must never read as off. */
fun widgetStatus(picture: Boolean, homeAssistant: Boolean, siren: Boolean?, lights: Boolean?, at: String): String {
    fun word(on: Boolean?) = when (on) { true -> "on"; false -> "off"; null -> "unknown" }
    return listOfNotNull(
        if (picture) null else "Can't reach Frigate",
        if (homeAssistant) "Siren ${word(siren)}, lights ${word(lights)}" else null,
        at,
    ).joinToString(" · ")
}
