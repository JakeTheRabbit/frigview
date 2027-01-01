package io.frigview.app

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.Coil
import coil.annotation.ExperimentalCoilApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ScrubTarget(
    val siteId: String,
    val camera: String,
    val centerEpochSec: Long,
)

data class FullScreenTarget(
    val siteId: String,
    val camera: String,
    val talk: Boolean = false,
)

/** Stays until the user has dismissed it, unlike a toast. */
data class NoticeMessage(val text: String, val bad: Boolean)

data class ToastMessage(
    val text: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val settings: StateFlow<AppSettings> = SettingsRepository.settings

    /** Settings that couldn't be read or saved. */
    val settingsProblem: StateFlow<String?> = SettingsRepository.problem

    val settingsLocked: StateFlow<Boolean> = SettingsRepository.locked

    private val _notice = MutableStateFlow<NoticeMessage?>(null)
    val notice: StateFlow<NoticeMessage?> = _notice.asStateFlow()

    private val _backupToSave = MutableStateFlow<String?>(null)

    /** The file name for a backup that is ready, until the user has been asked where to put it. */
    val backupToSave: StateFlow<String?> = _backupToSave.asStateFlow()

    /** Encrypted already. Kept here, as the app lock may take the screen away while a place is chosen. */
    private var backup: String? = null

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

    private val _toast = MutableStateFlow<ToastMessage?>(null)
    val toast: StateFlow<ToastMessage?> = _toast.asStateFlow()

    private val _siteStats = MutableStateFlow<Map<String, FrigateStats>>(emptyMap())
    val siteStats: StateFlow<Map<String, FrigateStats>> = _siteStats.asStateFlow()

    /** "siteId:camera" to the feature switches Frigate reports. A missing feature means unknown. */
    private val _cameraFeatures = MutableStateFlow<Map<String, Map<String, Boolean>>>(emptyMap())
    val cameraFeatures: StateFlow<Map<String, Map<String, Boolean>>> = _cameraFeatures.asStateFlow()

    private val _inForeground = MutableStateFlow(true)
    private val _activeTab = MutableStateFlow(0)
    private val activitySockets = mutableMapOf<String, WebSocket>()
    private val socketRetries = mutableMapOf<String, Retry>()
    private val eventDebounceJobs = mutableMapOf<String, Job>()
    private var lastDismissedAlert: PendingAlert? = null
    private var connectJob: Job? = null
    private var toastJob: Job? = null
    private var tidyJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        registerNetworkWatcher()
        refreshAllSites(reconnect = false)
        connectActivitySockets()

        // Lifecycle-aware HA polling: ZERO network calls when backgrounded or on Review/Settings tabs!
        viewModelScope.launch {
            while (isActive) {
                if (_inForeground.value && _activeTab.value in setOf(0, 1)) {
                    pollHaForSite(settings.value.activeSite().id)
                    delay(5000)
                } else {
                    delay(2000)
                }
            }
        }
        // Push-driven events come via WebSocket onEvent; this is only a gentle 45s foreground safety sync.
        viewModelScope.launch {
            while (isActive) {
                if (_inForeground.value) {
                    refreshEventsForSite(settings.value.activeSite().id)
                    delay(45_000)
                } else {
                    delay(3000)
                }
            }
        }
    }

    fun setForeground(inForeground: Boolean) {
        val was = _inForeground.value
        _inForeground.value = inForeground
        if (inForeground && !was) {
            connectActivitySockets()
            val id = settings.value.activeSite().id
            viewModelScope.launch {
                refreshSite(id)
                pollHaForSite(id)
            }
        } else if (!inForeground && was) {
            // Drop UI WebSockets when backgrounded (AlertMonitorService maintains its own if alerts are on).
            connectJob?.cancel()
            activitySockets.values.forEach { it.close(1000, "background") }
            activitySockets.clear()
        }
    }

    /** Settings that couldn't be read when the app started. */
    fun unlockSettings() {
        if (settingsLocked.value) viewModelScope.launch { settingsOpened(withContext(Dispatchers.IO) { SettingsRepository.unlock() }) }
    }

    fun startAgain() {
        viewModelScope.launch { settingsOpened(withContext(Dispatchers.IO) { SettingsRepository.startAgain() }) }
    }

    private fun settingsOpened(ok: Boolean) {
        if (!ok) return
        if (settings.value.notifPrefs.enabled) AlertMonitorService.syncRunning(getApplication(), true)
        refreshAllSites()
        connectActivitySockets()
    }

    fun setActiveTab(tab: Int) {
        _activeTab.value = tab
    }

    private fun registerNetworkWatcher() {
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        // Android reports the network you are already on right away; only a later one means reconnecting.
        var alreadyOn = cm.activeNetwork
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val known = network == alreadyOn
                alreadyOn = null
                if (known) return
                FrigateApi.clearResolvedHosts()
                HomeAssistantApi.clearResolvedHosts()
                viewModelScope.launch {
                    delay(800)
                    if (_inForeground.value) {
                        refreshAllSites()
                        connectActivitySockets()
                    }
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun connectActivitySockets() {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            val old = activitySockets.values.toList()
            activitySockets.clear()
            old.forEach { it.close(1000, "reconnect") }
            settings.value.sites.forEach { connectSocket(it) }
        }
    }

    private suspend fun connectSocket(site: SiteConfig) {
        if (!site.hasAnyUrl() || !_inForeground.value) return
        FrigateApi.resolveActiveBase(site)
        FrigateApi.ensureLogin(site)
        // A lot can change while waiting for an answer.
        if (!_inForeground.value || site.id in activitySockets || settings.value.siteById(site.id) == null) return
        val retry = socketRetries.getOrPut(site.id) { Retry(5_000L, 60_000L, SystemClock::elapsedRealtime) }
        var mine: WebSocket? = null
        mine = FrigateApi.openLiveSocket(
            site = site,
            onActivity = { map -> _activeMotion.update { it + (site.id to map) } },
            onFeature = { cam, feature, on -> setFeature(site.id, cam, feature, on) },
            onEvent = {
                if (eventDebounceJobs[site.id]?.isActive != true) {
                    eventDebounceJobs[site.id] = viewModelScope.launch {
                        delay(1200)
                        refreshEventsForSite(site.id)
                    }
                }
            },
            onClosed = {
                viewModelScope.launch {
                    // Skip sockets that were replaced on purpose or while app is backgrounded.
                    if (mine == null || activitySockets[site.id] !== mine || !_inForeground.value) return@launch
                    activitySockets.remove(site.id)
                    _activeMotion.update { it - site.id }
                    delay(retry.failed())
                    val current = settings.value.siteById(site.id)
                    if (current != null && _inForeground.value && site.id !in activitySockets) connectSocket(current)
                }
            },
            onOpened = retry::worked,
        )
        if (mine != null) activitySockets[site.id] = mine
    }

    private fun setFeature(siteId: String, camera: String, feature: String, on: Boolean) {
        val key = "$siteId:$camera"
        _cameraFeatures.update { it + (key to (it[key].orEmpty() + (feature to on))) }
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

    fun showToast(msg: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        val item = ToastMessage(msg, actionLabel, onAction)
        _toast.value = item
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(if (actionLabel != null) 4200L else 2800L)
            if (_toast.value == item) _toast.value = null
        }
    }

    fun clearToast() {
        toastJob?.cancel()
        _toast.value = null
    }

    fun dismissNotice() {
        _notice.value = null
    }

    fun toggleEcoMode() {
        val next = !settings.value.ecoMode
        SettingsRepository.update { it.copy(ecoMode = next) }
        if (next) LivePlayers.stopAll()
        showToast(if (next) "Eco mode ON — low battery snapshots (auto-live on motion)" else "Live video mode ON")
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
        showToast("Added $cleanName")
    }

    fun removeSite(siteId: String) {
        if (settings.value.sites.size <= 1) {
            showToast("Keep at least one Frigate server")
            return
        }
        activitySockets.remove(siteId)?.close(1000, "removed")
        socketRetries.remove(siteId)
        eventDebounceJobs.remove(siteId)?.cancel()
        val s = settings.value
        val site = s.siteById(siteId) ?: return
        val alerts = s.pendingAlerts.filter { it.siteId == siteId }
        SettingsRepository.update { it.withoutSite(siteId) }
        cancelNotifications(alerts)
        _cameras.update { it - siteId }
        _events.update { it - siteId }
        _siteOnline.update { it - siteId }
        _haState.update { it - siteId }
        _activeMotion.update { it - siteId }
        _siteStats.update { it - siteId }
        _cameraFeatures.update { all -> all.filterKeys { !it.startsWith("$siteId:") } }
        tidyAlertPictures(0)
        deleteOnceSaved(alerts.mapNotNull { it.thumbPath } + s.allowedCars.filter { it.siteId == siteId }.map { it.imagePath } + site.clientCertPath)
        clearPictureCache()
        showToast("Server removed")
    }

    /** The cache doesn't know which server a picture came from, and it fills up again by itself. */
    @OptIn(ExperimentalCoilApi::class)
    private fun clearPictureCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val loader = Coil.imageLoader(getApplication())
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
    }

    /** The files go last, so nothing that is still in the settings ever points at a missing file. */
    private fun deleteOnceSaved(paths: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            if (SettingsRepository.flushPendingSaves()) paths.forEach(SettingsRepository::deleteOwnFile)
        }
    }

    /** Waits, so that Undo still finds the picture. */
    private fun tidyAlertPictures(afterMs: Long = 10_000L) {
        tidyJob?.cancel()
        tidyJob = viewModelScope.launch(Dispatchers.IO) {
            delay(afterMs)
            SettingsRepository.tidyAlertPictures()
        }
    }

    private fun cancelNotifications(alerts: List<PendingAlert>) {
        val nm = getApplication<Application>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        alerts.forEach { nm.cancel(it.id.hashCode()) }
    }

    fun updateSiteConfig(site: SiteConfig) {
        site.problem()?.let {
            showToast("Not saved. $it")
            return
        }
        viewModelScope.launch {
            val old = settings.value.siteById(site.id) ?: return@launch
            val certChanged = site.clientCertPath != old.clientCertPath || site.clientCertPassword != old.clientCertPassword
            if (certChanged && site.clientCertPath.isNotBlank()) {
                val check = withContext(Dispatchers.IO) { NetworkClients.inspectClientCert(site.clientCertPath, site.clientCertPassword) }
                if (check.isFailure) {
                    showToast("Not saved. The client certificate can't be opened with that password.")
                    return@launch
                }
            }
            SettingsRepository.update { it.withSite(site) }
            if (site.clientCertPath != old.clientCertPath) deleteOnceSaved(listOf(old.clientCertPath))
            showToast("Saved ${site.name}")
            refreshSite(site.id)
            pollHaForSite(site.id)
            connectActivitySockets()
        }
    }

    fun setGridColumns(cols: Int) {
        SettingsRepository.update { it.copy(gridColumns = cols.coerceIn(1, 3)) }
    }

    fun toggleCameraHidden(siteId: String, cameraId: String) {
        val willHide = "$siteId:$cameraId" !in settings.value.hiddenCameras
        SettingsRepository.update { s ->
            s.copy(hiddenCameras = toggleHiddenCamera(s.hiddenCameras, siteId, cameraId))
        }
        showToast(if (willHide) "${friendlyCameraName(cameraId)} hidden from Live view" else "${friendlyCameraName(cameraId)} shown on Live view")
    }

    fun showAllCameras(siteId: String) {
        SettingsRepository.update { s ->
            s.copy(hiddenCameras = s.hiddenCameras.filterNot { it.startsWith("$siteId:") }.toSet())
        }
        showToast("Showing all cameras")
    }

    /** Persists Home console camera order & per-tile sizes silently without reconnecting sockets. */
    fun saveHomeLayout(siteId: String, homeCameras: List<String>, homeCameraSizes: Map<String, String>) {
        SettingsRepository.update { s ->
            s.copy(
                sites = s.sites.map {
                    if (it.id == siteId) it.copy(homeCameras = homeCameras, homeCameraSizes = homeCameraSizes) else it
                }
            )
        }
    }

    fun toggleAutoBringToTop() {
        SettingsRepository.update { it.copy(autoBringActiveToTop = !it.autoBringActiveToTop) }
        showToast(if (settings.value.autoBringActiveToTop) "Busy cameras move to the top" else "Fixed camera order")
    }

    fun setSecurityMode(mode: SecurityMode) {
        SettingsRepository.update { it.withSecurityMode(mode) }
        showToast(if (mode == SecurityMode.NIGHT) "Night mode on" else "Day mode on")
    }

    fun openFullScreen(siteId: String, camera: String, talk: Boolean = false) {
        _fullScreenTarget.value = FullScreenTarget(siteId, camera, talk)
    }

    /** Asked to talk once, on opening. Coming back from a floating video or the lock must not open the microphone. */
    fun talkStarted() {
        _fullScreenTarget.update { it?.copy(talk = false) }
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

    fun refreshAllSites(reconnect: Boolean = true) {
        if (reconnect) _reconnectEpoch.value += 1
        viewModelScope.launch {
            coroutineScope {
                for (site in settings.value.sites) {
                    launch { refreshSite(site.id) }
                    launch { pollHaForSite(site.id) }
                }
            }
        }
    }

    private suspend fun refreshSite(siteId: String) = coroutineScope {
        val cfg = SettingsRepository.siteConfig(siteId)
        if (!cfg.hasAnyUrl()) {
            _siteOnline.value = _siteOnline.value - siteId
            return@coroutineScope
        }
        FrigateApi.resolveActiveBase(cfg)
        val camsDef = async { FrigateApi.fetchCameras(cfg) }
        val eventsDef = async { FrigateApi.fetchRecentEvents(cfg, limit = 30) }
        val statsDef = async { FrigateApi.fetchStats(cfg) }

        val cams = camsDef.await()
        _siteOnline.value = _siteOnline.value + (siteId to cams.isNotEmpty())
        if (cams.isNotEmpty()) {
            _cameras.value = _cameras.value + (siteId to cams)
            // The config is only a starting point. Once the live socket has reported a switch, it knows better.
            for (cam in cams) {
                val known = _cameraFeatures.value["$siteId:${cam.id}"].orEmpty()
                cam.features.forEach { (feature, on) -> if (feature !in known) setFeature(siteId, cam.id, feature, on) }
            }
        }
        val evs = eventsDef.await()
        if (evs.isNotEmpty()) _events.value = _events.value + (siteId to evs)
        statsDef.await()?.let { _siteStats.value = _siteStats.value + (siteId to it) }
    }

    fun refreshStats(siteId: String) {
        viewModelScope.launch {
            val cfg = SettingsRepository.siteConfig(siteId)
            if (!cfg.hasAnyUrl()) return@launch
            val stats = FrigateApi.fetchStats(cfg)
            if (stats != null) _siteStats.value = _siteStats.value + (siteId to stats)
        }
    }

    private suspend fun refreshEventsForSite(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        if (!cfg.hasAnyUrl()) return
        val evs = FrigateApi.fetchRecentEvents(cfg, limit = 30)
        if (evs.isNotEmpty()) _events.value = _events.value + (siteId to evs)
    }

    private suspend fun pollHaForSite(siteId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        if (!cfg.hasHaConfigured()) return
        val cur = _haState.value[siteId] ?: HaSecuritySnapshot()
        val next = HomeAssistantApi.fetchSecuritySnapshot(cfg, cur)
        // A command may have started or finished in the meantime.
        _haState.update { it + (siteId to next.copy(busy = it[siteId]?.busy == true, problem = HomeAssistantApi.problemWith(siteId).takeIf { !next.connected })) }
    }

    private fun updateHa(siteId: String, change: (HaSecuritySnapshot) -> HaSecuritySnapshot) {
        _haState.update { it + (siteId to change(it[siteId] ?: HaSecuritySnapshot())) }
    }

    fun toggleAlarms(siteId: String) = toggleHaSwitch(siteId, "Siren", { it.alarmsEntity }) { s, on -> s.copy(alarmsOn = on) }

    fun toggleFloodlights(siteId: String) = toggleHaSwitch(siteId, "Floodlights", { it.floodlightsEntity }) { s, on -> s.copy(floodlightsOn = on) }

    fun toggleIndoorLights(siteId: String) = toggleHaSwitch(siteId, "Indoor lights", { it.indoorLightsEntity }) { s, on -> s.copy(indoorLightsOn = on) }

    /** Reads the real state first, so a switch we have lost track of is never flipped the wrong way. */
    private fun toggleHaSwitch(
        siteId: String,
        name: String,
        entity: (SiteConfig) -> String,
        apply: (HaSecuritySnapshot, Boolean?) -> HaSecuritySnapshot,
    ) {
        val cfg = SettingsRepository.siteConfig(siteId)
        updateHa(siteId) { it.copy(busy = true) }
        viewModelScope.launch {
            val now = HomeAssistantApi.getBoolean(cfg, entity(cfg))
            if (now == null) {
                updateHa(siteId) { it.copy(busy = false) }
                showToast("Can't reach Home Assistant. Nothing was changed.")
                return@launch
            }
            val res = HomeAssistantApi.setToggleEntity(cfg, entity(cfg), !now)
            // Without an answer it may have gone either way.
            val state = if (res.isSuccess) !now else now.takeIf { res.exceptionOrNull() !is OutcomeUnknown }
            updateHa(siteId) { apply(it, state).copy(busy = false) }
            showToast(res.exceptionOrNull()?.let { whyNot(name, it) } ?: "$name ${if (now) "off" else "on"}")
        }
    }

    private fun whyNot(name: String, e: Throwable): String =
        if (e is OutcomeUnknown) "$name: ${e.message}" else "$name didn't change: ${e.message ?: "failed"}"

    /** Always an explicit lock or unlock, never "the opposite of what we think it is". */
    fun setLock(siteId: String, lock: Boolean, secondDoor: Boolean = false) {
        val cfg = SettingsRepository.siteConfig(siteId)
        val entity = if (secondDoor) cfg.secondLockEntity else cfg.lockEntity
        val label = (if (secondDoor) cfg.secondLockEntityLabel else cfg.lockEntityLabel).ifBlank { if (secondDoor) "Entrance door" else "Front door" }
        if (entity.isBlank()) {
            showToast("Set up $label in Home configure")
            return
        }
        updateHa(siteId) { it.copy(busy = true) }
        viewModelScope.launch {
            val res = HomeAssistantApi.setLock(cfg, entity, lock)
            updateHa(siteId) {
                if (secondDoor) it.copy(busy = false, secondLockLocked = if (res.isSuccess) null else it.secondLockLocked)
                else it.copy(busy = false, lockLocked = if (res.isSuccess) null else it.lockLocked)
            }
            val word = when (doorWords(entity).first to lock) {
                "Open" to true -> "Closing"
                "Open" to false -> "Opening"
                "Unlock" to true -> "Locking"
                else -> "Unlocking"
            }
            showToast(res.exceptionOrNull()?.let { whyNot(label, it) } ?: "$word $label")
            delay(1500)
            pollHaForSite(siteId)
        }
    }

    fun toggleCameraLight(siteId: String, cameraId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        val entity = cfg.cameraLightEntities[cameraId].orEmpty()
        if (entity.isBlank()) return
        toggleHaSwitch(siteId, "${friendlyCameraName(cameraId)} light", { entity }) { s, on ->
            s.copy(cameraLightsOn = if (on == null) s.cameraLightsOn - cameraId else s.cameraLightsOn + (cameraId to on))
        }
    }

    fun toggleCameraSiren(siteId: String, cameraId: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        val entity = cfg.cameraSirenEntities[cameraId].orEmpty()
        if (entity.isBlank()) return
        toggleHaSwitch(siteId, "${friendlyCameraName(cameraId)} siren", { entity }) { s, on ->
            s.copy(cameraSirensOn = if (on == null) s.cameraSirensOn - cameraId else s.cameraSirensOn + (cameraId to on))
        }
    }

    fun speakCameraTts(siteId: String, message: String) {
        val cfg = SettingsRepository.siteConfig(siteId)
        viewModelScope.launch {
            val res = HomeAssistantApi.speakCameraTts(cfg, cfg.ttsScriptEntity, message)
            showToast(if (res.isSuccess) "Spoke: \"$message\"" else "The camera may not have said it. ${res.exceptionOrNull()?.message.orEmpty()}")
        }
    }

    fun dismissAlert(id: String, offerUndo: Boolean = true) {
        val removed = settings.value.pendingAlerts.firstOrNull { it.id == id }
        SettingsRepository.update { s -> s.copy(pendingAlerts = s.pendingAlerts.filterNot { it.id == id }) }
        val nm = getApplication<Application>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(id.hashCode())
        tidyAlertPictures()
        if (offerUndo && removed != null) {
            lastDismissedAlert = removed
            showToast("Alert dismissed", actionLabel = "Undo") { undoLastDismiss() }
        }
    }

    fun undoLastDismiss() {
        val alert = lastDismissedAlert ?: return
        lastDismissedAlert = null
        SettingsRepository.update { s -> s.copy(pendingAlerts = restoreAlert(s.pendingAlerts, alert)) }
        clearToast()
    }

    fun dismissAllAlerts(siteId: String? = null) {
        val toClear = settings.value.pendingAlerts.filter { siteId == null || it.siteId == siteId }
        SettingsRepository.update { s ->
            s.copy(pendingAlerts = if (siteId == null) emptyList() else s.pendingAlerts.filterNot { it.siteId == siteId })
        }
        cancelNotifications(toClear)
        tidyAlertPictures()
    }

    fun markKnownFromAlert(alert: PendingAlert, label: String, plate: String?, notifyNextTime: Boolean, ignoreSpot: Boolean) {
        viewModelScope.launch {
            val photo = withContext(Dispatchers.IO) { alert.thumbPath?.let(::File)?.takeIf { it.exists() }?.readBytes() }
            saveKnown(alert.siteId, alert.camera, alert.isPerson, alert.boxNorm, photo, label, plate, notifyNextTime, ignoreSpot)
            dismissAlert(alert.id, offerUndo = false)
            if (!alert.eventId.isNullOrBlank()) {
                FrigateApi.setEventSubLabel(SettingsRepository.siteConfig(alert.siteId), alert.eventId, label)
            }
        }
    }

    fun markKnownFromEvent(ev: FrigateEvent, label: String, plate: String?, notifyNextTime: Boolean, ignoreSpot: Boolean) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(ev.siteId)
            val photo = FrigateApi.fetchBytes(site, FrigateApi.thumbnailUrl(site, ev.id))
            saveKnown(ev.siteId, ev.camera, ev.label == "person", ev.boxNorm, photo, label, plate, notifyNextTime, ignoreSpot)
            FrigateApi.setEventSubLabel(site, ev.id, label)
        }
    }

    private suspend fun saveKnown(
        siteId: String,
        camera: String,
        isPerson: Boolean,
        boxNorm: List<Float>?,
        photo: ByteArray?,
        label: String,
        plate: String?,
        notifyNextTime: Boolean,
        ignoreSpot: Boolean,
    ) {
        val cleanPlate = plate?.let(::normalizePlate)?.takeIf { it.isNotBlank() && !isPerson }
        val parked = ignoreSpot && !isPerson && boxNorm != null
        val id = "${if (parked) "parked" else "known"}-${System.currentTimeMillis()}"
        // Without the photo it is still worth saving.
        val savedPath = photo?.let { bytes ->
            withContext(Dispatchers.IO) {
                runCatching { File(SettingsRepository.allowedCarsDir(), "$id.jpg").apply { writeBytes(bytes) }.absolutePath }.getOrNull()
            }
        }.orEmpty()
        val entry = AllowedCar(
            id = id,
            label = label,
            siteId = siteId,
            camera = camera,
            isParked = parked,
            imagePath = savedPath,
            boxNorm = boxNorm,
            entityType = if (isPerson) "person" else "vehicle",
            plate = cleanPlate,
            subLabel = label,
            notifyOnMatch = notifyNextTime,
        )
        SettingsRepository.update { s ->
            val plates = if (cleanPlate == null) s.allowedPlates
            else s.allowedPlates.filterNot { normalizePlate(it.plate) == cleanPlate && it.siteId == siteId } +
                AllowedPlate(cleanPlate, label, notifyOnMatch = notifyNextTime, siteId = siteId)
            s.copy(allowedPlates = plates, allowedCars = s.allowedCars + entry)
        }
        showToast("Saved $label")
    }

    fun toggleFavoriteCamera(siteId: String, cameraId: String) {
        val key = "$siteId:$cameraId"
        SettingsRepository.update { s ->
            val next = if (key in s.favoriteCameras) s.favoriteCameras - key else s.favoriteCameras + key
            s.copy(favoriteCameras = next)
        }
        val added = key in settings.value.favoriteCameras
        showToast(if (added) "${friendlyCameraName(cameraId)} added to favorites" else "Removed from favorites")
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
        val until = System.currentTimeMillis() / 1000L + minutes * 60L
        SettingsRepository.update { s ->
            s.copy(notifPrefs = s.notifPrefs.copy(snoozeUntilEpochSec = until))
        }
        showToast(if (minutes <= 0) "Snooze cancelled" else "Alerts snoozed for ${minutes}m")
    }

    fun silenceCamera(siteId: String, camera: String, minutes: Int) {
        SettingsRepository.update { it.copy(notifPrefs = it.notifPrefs.silence("$siteId:$camera", minutes, System.currentTimeMillis() / 1000L)) }
        val name = friendlyCameraName(camera)
        showToast(if (minutes == 0) "$name can alert you again" else "$name silenced for ${SILENCE_CHOICES.first { it.first == minutes }.second}")
    }

    fun toggleBiometricLock(enabled: Boolean) {
        if (enabled && !canUnlockWithDevice(getApplication())) {
            showToast("Set a screen lock on this phone first")
            return
        }
        SettingsRepository.update { it.copy(biometricLockEnabled = enabled) }
        if (enabled) AlertMonitorService.cancelShownAlerts(getApplication())
        FrigViewWidgetProvider.refresh(getApplication())
        showToast(if (enabled) "App lock on" else "App lock off")
    }

    fun setCameraFeature(siteId: String, cameraId: String, feature: String, enabled: Boolean) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(siteId)
            val ok = when (FrigateApi.setCameraToggle(site, cameraId, feature, enabled)) {
                true -> true.also { setFeature(siteId, cameraId, feature, enabled) }
                false -> false
                null -> withTimeoutOrNull(5000) {
                    cameraFeatures.first { it["$siteId:$cameraId"]?.get(feature) == enabled }
                } != null
            }
            val what = when (feature) { "detect" -> "Detection"; "recordings" -> "Recording"; else -> "Snapshots" }
            showToast(
                if (ok) "$what ${if (enabled) "on" else "off"} for ${friendlyCameraName(cameraId)}"
                else "$what didn't change. This login may not be allowed to."
            )
        }
    }

    fun toggleEventRetain(ev: FrigateEvent, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(ev.siteId)
            val next = !ev.retainIndefinitely
            val ok = FrigateApi.setEventRetain(site, ev.id, next)
            if (ok) {
                showToast(if (next) "Saved. Frigate will keep it." else "No longer kept")
                refreshEventsForSite(ev.siteId)
            } else showToast("That didn't save. This login may not be allowed to.")
            onDone(ok)
        }
    }

    fun deleteEvent(ev: FrigateEvent, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(ev.siteId)
            val ok = FrigateApi.deleteEvent(site, ev.id)
            if (ok) {
                showToast("Deleted")
                refreshEventsForSite(ev.siteId)
            } else showToast("Not deleted. This login may not be allowed to.")
            onDone(ok)
        }
    }

    fun importConfigJson(raw: String) {
        viewModelScope.launch {
            val before = settings.value
            SettingsRepository.importConfigJson(raw)
                .onSuccess {
                    val now = settings.value
                    cancelNotifications(before.pendingAlerts - now.pendingAlerts.toSet())
                    if (now.notifPrefs.enabled != before.notifPrefs.enabled) AlertMonitorService.syncRunning(getApplication(), now.notifPrefs.enabled)
                    tidyAlertPictures(0)
                    showToast("Settings imported")
                    refreshAllSites()
                    connectActivitySockets()
                }
                .onFailure { showToast(it.message ?: "That isn't a FrigView config") }
        }
    }

    /** Everything needed to set FrigView up again, except photos and client certificates. */
    fun makeBackup(password: String) {
        viewModelScope.launch {
            backup = withContext(Dispatchers.Default) {
                Backup.lock(SettingsRepository.exportConfigJson(compact = true, includeSecrets = true, includeKnown = true), password)
            }
            _backupToSave.value = "FrigView-backup-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.json"
        }
    }

    fun backupAskedWhere() {
        _backupToSave.value = null
    }

    fun backupFailed(why: String) {
        backup = null
        _notice.value = NoticeMessage("The backup wasn't saved. $why", bad = true)
    }

    /** [uri] is null when the user went back without choosing a place. */
    fun writeBackup(uri: Uri?) {
        val text = backup
        backup = null
        if (uri == null) return
        viewModelScope.launch {
            val resolver = getApplication<Application>().contentResolver
            val ok = withContext(Dispatchers.IO) {
                val written = text != null && runCatching {
                    resolver.openOutputStream(uri, "wt")!!.use { it.write(text.encodeToByteArray()) }
                    // A full disk or a lost cloud drive doesn't always fail while writing.
                    resolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } == text
                }.getOrDefault(false)
                // Half a backup is worse than none.
                if (!written) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                written
            }
            if (ok) _notice.value = NoticeMessage("Backup saved. Keep the password safe: nobody can open the backup without it.", bad = false)
            else backupFailed("Try again, or choose another place.")
        }
    }

    fun captureParkedCar(siteId: String, camera: String, label: String) {
        viewModelScope.launch {
            val site = SettingsRepository.siteConfig(siteId)
            val ev = _events.value[siteId]?.firstOrNull {
                it.camera == camera && it.label in setOf("car", "truck", "motorcycle") && it.boxNorm != null
            }
            if (ev == null) {
                showToast("No car seen on ${friendlyCameraName(camera)} lately")
                return@launch
            }
            val photo = FrigateApi.fetchBytes(site, FrigateApi.thumbnailUrl(site, ev.id))
            saveKnown(siteId, camera, false, ev.boxNorm, photo, label.ifBlank { "Parked at ${friendlyCameraName(camera)}" }, ev.plate, notifyNextTime = false, ignoreSpot = true)
        }
    }

    /** The photo is only for the list. The plate is what gets matched. */
    fun importCarPhoto(uri: Uri, label: String, plate: String) {
        viewModelScope.launch {
            val added = SettingsRepository.importCarPhoto(uri, label, plate, settings.value.activeSite().id)
            showToast(if (added != null) "Added ${added.label}" else "That picture couldn't be opened")
        }
    }

    /** [siteId] null means at every server. */
    fun addAllowedPlate(plate: String, label: String, siteId: String?) {
        val norm = normalizePlate(plate)
        if (norm.isEmpty()) return
        SettingsRepository.update { s ->
            if (s.allowedPlates.any { normalizePlate(it.plate) == norm && it.siteId == siteId }) s
            else s.copy(allowedPlates = s.allowedPlates + AllowedPlate(norm, label.trim(), siteId = siteId))
        }
        showToast("Added plate $norm")
    }

    fun removeAllowedPlate(plate: AllowedPlate) {
        SettingsRepository.update { s -> s.copy(allowedPlates = s.allowedPlates - plate) }
    }

    fun removeAllowedCar(id: String) {
        val photo = settings.value.allowedCars.firstOrNull { it.id == id }?.imagePath.orEmpty()
        SettingsRepository.update { s -> s.copy(allowedCars = s.allowedCars.filterNot { it.id == id }) }
        deleteOnceSaved(listOf(photo))
    }

    fun updateNotifPrefs(transform: (NotificationPrefs) -> NotificationPrefs) {
        val was = settings.value.notifPrefs.enabled
        SettingsRepository.update { it.withNotifPrefs(transform(it.notifPrefs)) }
        val now = settings.value.notifPrefs.enabled
        if (now != was) AlertMonitorService.syncRunning(getApplication(), now)
    }
}
