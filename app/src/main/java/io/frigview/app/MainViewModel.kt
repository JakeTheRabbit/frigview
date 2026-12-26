package io.frigview.app

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.WebSocket
import java.io.File

data class ScrubTarget(
    val siteId: String,
    val camera: String,
    val centerEpochSec: Long,
)

data class FullScreenTarget(
    val siteId: String,
    val camera: String,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val settings: StateFlow<AppSettings> = SettingsRepository.settings

    private val _cameras = MutableStateFlow<Map<String, List<CameraInfo>>>(emptyMap())
    val cameras: StateFlow<Map<String, List<CameraInfo>>> = _cameras.asStateFlow()

    private val _events = MutableStateFlow<Map<String, List<FrigateEvent>>>(emptyMap())
    val events: StateFlow<Map<String, List<FrigateEvent>>> = _events.asStateFlow()

    private val _siteOnline = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val siteOnline: StateFlow<Map<String, Boolean>> = _siteOnline.asStateFlow()

    private val _haState = MutableStateFlow<Map<String, HaSecuritySnapshot>>(emptyMap())
    val haState: StateFlow<Map<String, HaSecuritySnapshot>> = _haState.asStateFlow()

    private val _activeMotion = MutableStateFlow<Map<String, Map<String, List<String>>>>(emptyMap())
    val activeMotion: StateFlow<Map<String, Map<String, List<String>>>> = _activeMotion.asStateFlow()

    private val _reconnectEpoch = MutableStateFlow(0)
    val reconnectEpoch: StateFlow<Int> = _reconnectEpoch.asStateFlow()

    private val _scrubTarget = MutableStateFlow<ScrubTarget?>(null)
    val scrubTarget: StateFlow<ScrubTarget?> = _scrubTarget.asStateFlow()

    private val _fullScreenTarget = MutableStateFlow<FullScreenTarget?>(null)
    val fullScreenTarget: StateFlow<FullScreenTarget?> = _fullScreenTarget.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private val _siteStats = MutableStateFlow<Map<String, FrigateStats>>(emptyMap())
    val siteStats: StateFlow<Map<String, FrigateStats>> = _siteStats.asStateFlow()

    private var activitySockets = mutableMapOf<String, WebSocket>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        registerNetworkWatcher()
        refreshAllSites()
        connectActivitySockets()

        viewModelScope.launch {
            while (isActive) {
                pollHaForSite(settings.value.activeSite().id)
                delay(3000)
            }
        }
        viewModelScope.launch {
            while (isActive) {
                refreshEventsForSite(settings.value.activeSite().id)
                delay(8000)
            }
        }
    }

    private fun registerNetworkWatcher() {
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                viewModelScope.launch {
                    delay(800)
                    _reconnectEpoch.value += 1
                    refreshAllSites()
                    connectActivitySockets()
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun connectActivitySockets() {
        viewModelScope.launch {
            activitySockets.values.forEach { it.close(1000, "reconnect") }
            activitySockets.clear()
            for (site in settings.value.sites) {
                if (site.baseUrl.isBlank()) continue
                FrigateApi.ensureLogin(site)
                val ws = FrigateApi.watchCameraActivity(site) { map ->
                    _activeMotion.value = _activeMotion.value + (site.id to map)
                }
                if (ws != null) activitySockets[site.id] = ws
            }
        }
    }

    override fun onCleared() {
        activitySockets.values.forEach { it.close(1000, "cleared") }
        activitySockets.clear()
        networkCallback?.let { cb ->
            val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        super.onCleared()
    }

    fun showToast(msg: String) {
        _toast.value = msg
        viewModelScope.launch {
            delay(2800)
            if (_toast.value == msg) _toast.value = null
        }
    }

    fun switchSite(siteId: String) {
        if (settings.value.activeSiteId != siteId) {
            SettingsRepository.update { it.copy(activeSiteId = siteId) }
        }
        viewModelScope.launch {
            refreshSite(siteId)
            pollHaForSite(siteId)
        }
    }

    fun addSite(name: String) {
        val id = "site-${System.currentTimeMillis()}"
        val cleanName = name.trim().ifBlank { "Frigate ${settings.value.sites.size + 1}" }
        val newSite = SiteConfig(id = id, name = cleanName)
        SettingsRepository.update { s ->
            s.copy(sites = s.sites + newSite, activeSiteId = id)
        }
        showToast("Added instance \"$cleanName\"")
    }

    fun removeSite(siteId: String) {
        if (settings.value.sites.size <= 1) {
            showToast("Keep at least one Frigate instance")
            return
        }
        activitySockets.remove(siteId)?.close(1000, "removed")
        SettingsRepository.update { s ->
            val remaining = s.sites.filterNot { it.id == siteId }
            val nextActive = if (s.activeSiteId == siteId) remaining.first().id else s.activeSiteId
            s.copy(sites = remaining, activeSiteId = nextActive)
        }
        showToast("Removed Frigate instance")
    }

    fun updateSiteConfig(site: SiteConfig) {
        SettingsRepository.update { s ->
            s.copy(sites = s.sites.map { if (it.id == site.id) site else it })
        }
        viewModelScope.launch {
            refreshSite(site.id)
            pollHaForSite(site.id)
            connectActivitySockets()
        }
        showToast("Saved ${site.name}")
    }

    fun setGridColumns(cols: Int) {
        SettingsRepository.update { it.copy(gridColumns = cols.coerceIn(1, 3)) }
    }

    fun toggleAutoBringToTop() {
        SettingsRepository.update { it.copy(autoBringActiveToTop = !it.autoBringActiveToTop) }
        showToast(if (settings.value.autoBringActiveToTop) "Active cameras float to top" else "Fixed camera order")
    }

    fun setSecurityMode(mode: SecurityMode) {
        SettingsRepository.update { it.copy(securityMode = mode) }
        showToast(if (mode == SecurityMode.NIGHT) "Night Mode ARMED" else "Day Mode active")
    }

    fun openFullScreen(siteId: String, camera: String) {
        _fullScreenTarget.value = FullScreenTarget(siteId, camera)
    }

    fun closeFullScreen() {
        _fullScreenTarget.value = null
    }

    fun openScrub(siteId: String, camera: String, centerEpochSec: Long = System.currentTimeMillis() / 1000L - 60) {
        _fullScreenTarget.value = null
        if (settings.value.activeSiteId != siteId) {
            SettingsRepository.update { it.copy(activeSiteId = siteId) }
        }
        _scrubTarget.value = ScrubTarget(siteId, camera, centerEpochSec)
    }

    fun closeScrub() {
        _scrubTarget.value = null
    }

    fun refreshAllSites() {
        viewModelScope.launch {
            for (site in settings.value.sites) {
                refreshSite(site.id)
                pollHaForSite(site.id)
            }
            _reconnectEpoch.value += 1
        }
    }

    private suspend fun refreshSite(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        if (cfg.baseUrl.isBlank()) {
            _siteOnline.value = _siteOnline.value - siteId
            return
        }
        val cams = FrigateApi.fetchCameras(cfg)
        _siteOnline.value = _siteOnline.value + (siteId to cams.isNotEmpty())
        if (cams.isNotEmpty()) {
            _cameras.value = _cameras.value + (siteId to cams)
        }
        refreshEventsForSite(siteId)
        refreshStats(siteId)
    }

    fun refreshStats(siteId: String) {
        viewModelScope.launch {
            val cfg = SettingsRepository.siteConfig(siteId)
            if (cfg.baseUrl.isBlank()) return@launch
            val stats = FrigateApi.fetchStats(cfg)
            if (stats != null) _siteStats.value = _siteStats.value + (siteId to stats)
        }
    }

    private suspend fun refreshEventsForSite(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        if (cfg.baseUrl.isBlank()) return
        val evs = FrigateApi.fetchRecentEvents(cfg, limit = 30)
        if (evs.isNotEmpty()) _events.value = _events.value + (siteId to evs)
    }

    private suspend fun pollHaForSite(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        if (cfg.haUrl.isBlank() || cfg.haToken.isBlank()) return
        val alarms = if (cfg.alarmsEntity.isNotBlank()) HomeAssistantApi.getBoolean(cfg.haUrl, cfg.haToken, cfg.alarmsEntity) else null
        val flood = if (cfg.floodlightsEntity.isNotBlank()) HomeAssistantApi.getBoolean(cfg.haUrl, cfg.haToken, cfg.floodlightsEntity) else null
        val indoor = if (cfg.indoorLightsEntity.isNotBlank()) HomeAssistantApi.getBoolean(cfg.haUrl, cfg.haToken, cfg.indoorLightsEntity) else null
        val lock = if (cfg.lockEntity.isNotBlank()) HomeAssistantApi.getState(cfg.haUrl, cfg.haToken, cfg.lockEntity)?.let { it == "locked" } else null
        val panel = if (cfg.alarmPanelEntity.isNotBlank()) HomeAssistantApi.getState(cfg.haUrl, cfg.haToken, cfg.alarmPanelEntity) else null

        val cur = _haState.value[siteId] ?: HaSecuritySnapshot()
        _haState.value = _haState.value + (
            siteId to cur.copy(
                connected = alarms != null || flood != null || indoor != null || lock != null || panel != null,
                alarmsOn = alarms ?: cur.alarmsOn,
                floodlightsOn = flood ?: cur.floodlightsOn,
                indoorLightsOn = indoor ?: cur.indoorLightsOn,
                lockLocked = lock ?: cur.lockLocked,
                alarmPanelState = panel ?: cur.alarmPanelState,
            )
        )
    }

    fun toggleAlarms(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        val cur = _haState.value[siteId] ?: HaSecuritySnapshot()
        val next = !cur.alarmsOn
        _haState.value = _haState.value + (siteId to cur.copy(busy = true))
        viewModelScope.launch {
            val res = HomeAssistantApi.setToggleEntity(cfg.haUrl, cfg.haToken, cfg.alarmsEntity, next)
            if (res.isSuccess) {
                _haState.value = _haState.value + (siteId to cur.copy(alarmsOn = next, busy = false, connected = true))
                showToast(if (next) "Alarms ON" else "Alarms OFF")
            } else {
                _haState.value = _haState.value + (siteId to cur.copy(busy = false))
                showToast("HA error: ${res.exceptionOrNull()?.message ?: "failed"}")
            }
        }
    }

    fun toggleFloodlights(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        val cur = _haState.value[siteId] ?: HaSecuritySnapshot()
        val next = !cur.floodlightsOn
        _haState.value = _haState.value + (siteId to cur.copy(busy = true))
        viewModelScope.launch {
            val res = HomeAssistantApi.setToggleEntity(cfg.haUrl, cfg.haToken, cfg.floodlightsEntity, next)
            if (res.isSuccess) {
                _haState.value = _haState.value + (siteId to cur.copy(floodlightsOn = next, busy = false, connected = true))
                showToast(if (next) "Floodlights ON" else "Floodlights OFF")
            } else {
                _haState.value = _haState.value + (siteId to cur.copy(busy = false))
                showToast("HA error: ${res.exceptionOrNull()?.message ?: "failed"}")
            }
        }
    }

    fun toggleIndoorLights(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        val cur = _haState.value[siteId] ?: HaSecuritySnapshot()
        val next = !cur.indoorLightsOn
        viewModelScope.launch {
            val res = HomeAssistantApi.setToggleEntity(cfg.haUrl, cfg.haToken, cfg.indoorLightsEntity, next)
            if (res.isSuccess) {
                _haState.value = _haState.value + (siteId to cur.copy(indoorLightsOn = next))
                showToast(if (next) "Indoor lights ON" else "Indoor lights OFF")
            } else showToast("HA indoor lights failed")
        }
    }

    fun toggleLock(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        val cur = _haState.value[siteId] ?: HaSecuritySnapshot()
        val nextLock = !(cur.lockLocked ?: true)
        viewModelScope.launch {
            val res = HomeAssistantApi.setLock(cfg.haUrl, cfg.haToken, cfg.lockEntity, nextLock)
            if (res.isSuccess) {
                _haState.value = _haState.value + (siteId to cur.copy(lockLocked = nextLock))
                showToast(if (nextLock) "Locked" else "Unlocked")
            } else showToast("HA lock toggle failed")
        }
    }

    fun speakCameraTts(siteId: String, message: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        viewModelScope.launch {
            val res = HomeAssistantApi.speakCameraTts(cfg.haUrl, cfg.haToken, cfg.ttsScriptEntity, message)
            showToast(if (res.isSuccess) "Spoke: \"$message\"" else "Camera TTS failed")
        }
    }

    fun dismissAlert(id: String) {
        SettingsRepository.update { s -> s.copy(pendingAlerts = s.pendingAlerts.filterNot { it.id == id }) }
    }

    fun dismissAllAlerts() {
        SettingsRepository.update { it.copy(pendingAlerts = emptyList()) }
    }

    fun allowCarFromAlert(alert: PendingAlert) {
        markKnownFromAlert(
            alert = alert,
            label = alert.plate ?: "Allowed (${friendlyCameraName(alert.camera)})",
            plate = alert.plate,
            notifyNextTime = false,
        )
    }

    fun markKnownFromAlert(
        alert: PendingAlert,
        label: String,
        plate: String?,
        notifyNextTime: Boolean,
    ) {
        viewModelScope.launch {
            val cleanPlate = plate?.let(::normalizePlate)?.takeIf { it.isNotBlank() }
            if (!alert.isPerson && cleanPlate != null) {
                SettingsRepository.update { s ->
                    val filtered = s.allowedPlates.filterNot { normalizePlate(it.plate) == cleanPlate }
                    s.copy(allowedPlates = filtered + AllowedPlate(cleanPlate, label, notifyOnMatch = notifyNextTime))
                }
            }
            val id = "known-${System.currentTimeMillis()}"
            var savedPath = ""
            var sig: List<Float>? = null
            alert.thumbPath?.let { path ->
                val f = File(path)
                if (f.exists()) {
                    val bytes = f.readBytes()
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bmp ->
                        sig = computeBitmapSignature(bmp)
                        bmp.recycle()
                    }
                    val dest = File(SettingsRepository.allowedCarsDir(), "$id.jpg")
                    dest.writeBytes(bytes)
                    savedPath = dest.absolutePath
                }
            }
            val entry = AllowedCar(
                id = id,
                label = label,
                siteId = alert.siteId,
                camera = alert.camera,
                isParked = !alert.isPerson && alert.boxNorm != null,
                imagePath = savedPath,
                boxNorm = alert.boxNorm,
                signature = sig,
                entityType = if (alert.isPerson) "person" else "vehicle",
                plate = cleanPlate,
                subLabel = label,
                notifyOnMatch = notifyNextTime,
            )
            SettingsRepository.update { s ->
                s.copy(
                    allowedCars = s.allowedCars + entry,
                    pendingAlerts = s.pendingAlerts.filterNot { it.id == alert.id },
                )
            }
            // Also teach Frigate the sub-label if we have an eventId
            if (!alert.eventId.isNullOrBlank()) {
                val site = SettingsRepository.siteConfig(alert.siteId)
                FrigateApi.setEventSubLabel(site, alert.eventId, label)
            }
            val modeText = if (notifyNextTime) "will notify as \"$label\"" else "muted for future alerts"
            showToast("Marked known: $label ($modeText)")
        }
    }

    fun markKnownFromEvent(
        ev: FrigateEvent,
        label: String,
        plate: String?,
        notifyNextTime: Boolean,
    ) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(ev.siteId)
            val isPerson = ev.label == "person"
            val cleanPlate = plate?.let(::normalizePlate)?.takeIf { it.isNotBlank() }
            if (!isPerson && cleanPlate != null) {
                SettingsRepository.update { s ->
                    val filtered = s.allowedPlates.filterNot { normalizePlate(it.plate) == cleanPlate }
                    s.copy(allowedPlates = filtered + AllowedPlate(cleanPlate, label, notifyOnMatch = notifyNextTime))
                }
            }
            val id = "known-${System.currentTimeMillis()}"
            var savedPath = ""
            var sig: List<Float>? = null
            val bytes = FrigateApi.fetchBytes(site, FrigateApi.thumbnailUrl(site, ev.id))
            if (bytes != null) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bmp ->
                    sig = computeBitmapSignature(bmp)
                    bmp.recycle()
                }
                val dest = File(SettingsRepository.allowedCarsDir(), "$id.jpg")
                dest.writeBytes(bytes)
                savedPath = dest.absolutePath
            }
            val entry = AllowedCar(
                id = id,
                label = label,
                siteId = ev.siteId,
                camera = ev.camera,
                isParked = !isPerson && ev.boxNorm != null,
                imagePath = savedPath,
                boxNorm = ev.boxNorm,
                signature = sig,
                entityType = if (isPerson) "person" else "vehicle",
                plate = cleanPlate,
                subLabel = label,
                notifyOnMatch = notifyNextTime,
            )
            SettingsRepository.update { it.copy(allowedCars = it.allowedCars + entry) }
            FrigateApi.setEventSubLabel(site, ev.id, label)
            val modeText = if (notifyNextTime) "will notify" else "muted"
            showToast("Saved known: $label ($modeText)")
        }
    }

    fun toggleFavoriteCamera(siteId: String, cameraId: String) {
        val key = "$siteId:$cameraId"
        SettingsRepository.update { s ->
            val next = if (key in s.favoriteCameras) s.favoriteCameras - key else s.favoriteCameras + key
            s.copy(favoriteCameras = next)
        }
        val added = key in settings.value.favoriteCameras
        showToast(if (added) "Pinned ${friendlyCameraName(cameraId)} to Favorites" else "Removed from Favorites")
    }

    fun moveCameraOrder(siteId: String, cameraId: String, delta: Int) {
        val cams = _cameras.value[siteId].orEmpty().map { it.id }
        if (cams.isEmpty()) return
        val curOrder = settings.value.customCameraOrder[siteId]?.filter { it in cams }?.let { saved ->
            saved + cams.filterNot { it in saved }
        } ?: cams
        val idx = curOrder.indexOf(cameraId)
        val target = (idx + delta).coerceIn(0, curOrder.lastIndex)
        if (idx < 0 || idx == target) return
        val mutable = curOrder.toMutableList()
        val item = mutable.removeAt(idx)
        mutable.add(target, item)
        SettingsRepository.update { s ->
            s.copy(customCameraOrder = s.customCameraOrder + (siteId to mutable))
        }
    }

    fun snoozeAlerts(minutes: Int) {
        val until = if (minutes <= 0) 0L else System.currentTimeMillis() / 1000L + minutes * 60L
        SettingsRepository.update { s ->
            s.copy(notifPrefs = s.notifPrefs.copy(snoozeUntilEpochSec = until))
        }
        showToast(if (minutes <= 0) "Snooze cancelled" else "Alerts snoozed for ${minutes}m")
    }

    fun toggleBiometricLock(enabled: Boolean) {
        SettingsRepository.update { it.copy(biometricLockEnabled = enabled) }
        showToast(if (enabled) "Biometric app lock enabled" else "Biometric app lock disabled")
    }

    fun setCameraPrivacyToggle(siteId: String, cameraId: String, feature: String, enabled: Boolean) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(siteId)
            val ok = FrigateApi.setCameraToggle(site, cameraId, feature, enabled)
            showToast(if (ok) "${friendlyCameraName(cameraId)} $feature ${if (enabled) "ON" else "OFF"}" else "Failed to toggle $feature")
        }
    }

    fun toggleEventRetain(ev: FrigateEvent, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(ev.siteId)
            val next = !ev.retainIndefinitely
            val ok = FrigateApi.setEventRetain(site, ev.id, next)
            if (ok) {
                showToast(if (next) "Starred & retained event" else "Removed retention lock")
                refreshEventsForSite(ev.siteId)
            } else showToast("Failed to update retain")
            onDone(ok)
        }
    }

    fun deleteEvent(ev: FrigateEvent, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(ev.siteId)
            val ok = FrigateApi.deleteEvent(site, ev.id)
            if (ok) {
                showToast("Deleted event")
                refreshEventsForSite(ev.siteId)
            } else showToast("Failed to delete event")
            onDone(ok)
        }
    }

    fun importConfigJson(raw: String) {
        val res = SettingsRepository.importConfigJson(raw)
        if (res.isSuccess) {
            showToast("Imported ${res.getOrNull()} Frigate instance(s)")
            refreshAllSites()
        } else {
            showToast("Import failed: ${res.exceptionOrNull()?.message ?: "invalid JSON"}")
        }
    }

    fun captureParkedCar(siteId: String, camera: String, label: String) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(siteId)
            val ev = _events.value[siteId]?.firstOrNull {
                it.camera == camera && it.label in setOf("car", "truck", "motorcycle")
            }
            val path = if (ev != null) FrigateApi.thumbnailUrl(site, ev.id) else FrigateApi.latestSnapshotUrl(site, camera)
            val bytes = FrigateApi.fetchBytes(site, path)
            if (bytes == null) {
                showToast("Could not grab snapshot")
                return@launch
            }
            var sig: List<Float>? = null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bmp ->
                sig = computeBitmapSignature(bmp)
                bmp.recycle()
            }
            val id = "parked-${System.currentTimeMillis()}"
            val dest = File(SettingsRepository.allowedCarsDir(), "$id.jpg")
            dest.writeBytes(bytes)
            val entry = AllowedCar(
                id = id,
                label = label.ifBlank { "Parked on ${friendlyCameraName(camera)}" },
                siteId = siteId,
                camera = camera,
                isParked = true,
                imagePath = dest.absolutePath,
                boxNorm = ev?.boxNorm,
                signature = sig,
            )
            SettingsRepository.update { it.copy(allowedCars = it.allowedCars + entry) }
            showToast("Ignored parked car on ${friendlyCameraName(camera)}")
        }
    }

    fun importCarPhoto(uri: Uri, label: String) {
        val added = SettingsRepository.importCarPhoto(uri, label, settings.value.activeSite().id)
        showToast(if (added != null) "Added car image: ${added.label}" else "Could not import image")
    }

    fun addAllowedPlate(plate: String, label: String) {
        val norm = normalizePlate(plate)
        if (norm.isEmpty()) return
        SettingsRepository.update { s ->
            if (s.allowedPlates.any { normalizePlate(it.plate) == norm }) s
            else s.copy(allowedPlates = s.allowedPlates + AllowedPlate(norm, label.trim()))
        }
        showToast("Added plate $norm")
    }

    fun removeAllowedPlate(plate: String) {
        SettingsRepository.update { s -> s.copy(allowedPlates = s.allowedPlates.filterNot { it.plate == plate }) }
    }

    fun removeAllowedCar(id: String) {
        SettingsRepository.update { s -> s.copy(allowedCars = s.allowedCars.filterNot { it.id == id }) }
    }

    fun updateNotifPrefs(transform: (NotificationPrefs) -> NotificationPrefs) {
        SettingsRepository.update { s ->
            val next = transform(s.notifPrefs)
            AlertMonitorService.syncRunning(getApplication(), next.enabled)
            s.copy(notifPrefs = next)
        }
    }
}
