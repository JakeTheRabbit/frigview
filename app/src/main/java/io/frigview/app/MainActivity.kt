package io.frigview.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : FragmentActivity() {
    private val vm: MainViewModel by viewModels()
    private val isInPipModeState = MutableStateFlow(false)
    private val isUnlockedState = MutableStateFlow(true)

    private val requestNotifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && SettingsRepository.settings.value.notifPrefs.enabled) {
            AlertMonitorService.syncRunning(this, true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (SettingsRepository.settings.value.biometricLockEnabled) {
            isUnlockedState.value = false
        }
        handleNotificationIntent(intent)
        ensureNotificationPermissionAndService()

        setContent {
            val darkScheme = darkColorScheme(
                primary = AccentCyan,
                secondary = LiveGreen,
                background = BgDark,
                surface = PanelDark,
                onPrimary = BgDark,
                onBackground = TextBright,
                onSurface = TextBright,
            )
            val unlocked by isUnlockedState.collectAsState()
            val isInPip by isInPipModeState.collectAsState()

            LaunchedEffect(unlocked) {
                if (!unlocked && SettingsRepository.settings.value.biometricLockEnabled) {
                    triggerBiometric()
                }
            }

            MaterialTheme(colorScheme = darkScheme) {
                if (!unlocked && SettingsRepository.settings.value.biometricLockEnabled) {
                    BiometricLockOverlay(onRequestUnlock = { triggerBiometric() })
                } else {
                    FrigViewRoot(
                        vm = vm,
                        isInPipMode = isInPip,
                        onEnterPip = { enterCameraPip() },
                    )
                }
            }
        }
    }

    private fun triggerBiometric() {
        launchBiometricPrompt(
            activity = this,
            onSuccess = { isUnlockedState.value = true },
            onError = { vm.showToast(it) },
        )
    }

    private fun enterCameraPip() {
        runCatching {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }.onFailure {
            vm.showToast("PiP not supported on this device")
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState.value = isInPictureInPictureMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val cam = intent?.getStringExtra(AlertMonitorService.EXTRA_SCRUB_CAMERA) ?: return
        val siteId = intent.getStringExtra(AlertMonitorService.EXTRA_SITE_ID)
            ?: SettingsRepository.settings.value.activeSite().id
        val ts = intent.getLongExtra(AlertMonitorService.EXTRA_SCRUB_TS, System.currentTimeMillis() / 1000L - 30)
        vm.openScrub(siteId, cam, ts - 5)
    }

    private fun ensureNotificationPermissionAndService() {
        if (!SettingsRepository.settings.value.notifPrefs.enabled) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) AlertMonitorService.syncRunning(this, true)
            else requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            AlertMonitorService.syncRunning(this, true)
        }
    }
}

@Composable
private fun FrigViewRoot(
    vm: MainViewModel,
    isInPipMode: Boolean,
    onEnterPip: () -> Unit,
) {
    val settings by vm.settings.collectAsState()
    val cameras by vm.cameras.collectAsState()
    val events by vm.events.collectAsState()
    val online by vm.siteOnline.collectAsState()
    val haState by vm.haState.collectAsState()
    val activeMotion by vm.activeMotion.collectAsState()
    val siteStats by vm.siteStats.collectAsState()
    val reconnectEpoch by vm.reconnectEpoch.collectAsState()
    val scrubTarget by vm.scrubTarget.collectAsState()
    val fullScreenTarget by vm.fullScreenTarget.collectAsState()
    val toast by vm.toast.collectAsState()

    var tab by remember { mutableIntStateOf(0) }
    val activeSite = settings.activeSite()
    val activeCams = cameras[activeSite.id].orEmpty()
    val activeHa = haState[activeSite.id] ?: HaSecuritySnapshot()

    Box(Modifier.fillMaxSize().background(BgDark)) {
        when {
            fullScreenTarget != null -> {
                val f = fullScreenTarget!!
                val fSite = SettingsRepository.siteConfig(f.siteId)
                val fCam = cameras[f.siteId]?.firstOrNull { it.id == f.camera }
                    ?: CameraInfo(f.camera, friendlyCameraName(f.camera), "${f.camera}_sub", f.camera, true)
                FullScreenLiveOverlay(
                    site = fSite,
                    camera = fCam,
                    reconnectEpoch = reconnectEpoch,
                    isInPipMode = isInPipMode,
                    onEnterPip = onEnterPip,
                    onTogglePrivacy = { feature, on -> vm.setCameraPrivacyToggle(f.siteId, f.camera, feature, on) },
                    onOpenScrub = { vm.openScrub(f.siteId, f.camera) },
                    onToast = { vm.showToast(it) },
                    onClose = { vm.closeFullScreen() },
                )
            }

            scrubTarget != null -> {
                val t = scrubTarget!!
                val tSite = SettingsRepository.siteConfig(t.siteId)
                SplitScrubOverlay(
                    target = t,
                    site = tSite,
                    cameras = cameras[t.siteId].orEmpty(),
                    haState = haState[t.siteId] ?: HaSecuritySnapshot(),
                    reconnectEpoch = reconnectEpoch,
                    onSelectCamera = { cam -> vm.openScrub(t.siteId, cam, t.centerEpochSec) },
                    onOpenFullScreen = { cam -> vm.openFullScreen(t.siteId, cam) },
                    onToggleAlarms = { vm.toggleAlarms(t.siteId) },
                    onToggleFloodlights = { vm.toggleFloodlights(t.siteId) },
                    onToast = { vm.showToast(it) },
                    onClose = { vm.closeScrub() },
                )
            }

            else -> {
                Scaffold(
                    containerColor = BgDark,
                    topBar = { OfflineStatusBanner(settings = settings, online = online) },
                    bottomBar = {
                        Column(modifier = Modifier.background(PanelDark)) {
                            BottomThumbControlBar(
                                settings = settings,
                                online = online,
                                onSwitchSite = { vm.switchSite(it) },
                                onToggleMode = {
                                    val next = if (settings.securityMode == SecurityMode.DAY) SecurityMode.NIGHT else SecurityMode.DAY
                                    vm.setSecurityMode(next)
                                },
                                onCycleGrid = {
                                    val next = when (settings.gridColumns) { 1 -> 2; 2 -> 3; else -> 1 }
                                    vm.setGridColumns(next)
                                },
                                onRefresh = { vm.refreshAllSites() },
                            )
                            NavigationBar(containerColor = PanelDark) {
                                NavigationBarItem(
                                    selected = tab == 0,
                                    onClick = { tab = 0 },
                                    icon = { Icon(Icons.Default.Videocam, contentDescription = null) },
                                    label = { Text("Live") },
                                )
                                NavigationBarItem(
                                    selected = tab == 1,
                                    onClick = { tab = 1 },
                                    icon = { Icon(Icons.Default.Security, contentDescription = null) },
                                    label = { Text("Security") },
                                )
                                NavigationBarItem(
                                    selected = tab == 2,
                                    onClick = { tab = 2 },
                                    icon = {
                                        BadgedBox(
                                            badge = {
                                                if (settings.pendingAlerts.isNotEmpty()) {
                                                    Badge(containerColor = AlarmRed, contentColor = Color.White) {
                                                        Text("${settings.pendingAlerts.size}")
                                                    }
                                                }
                                            }
                                        ) { Icon(Icons.Default.Notifications, contentDescription = null) }
                                    },
                                    label = { Text("Alerts") },
                                )
                                NavigationBarItem(
                                    selected = tab == 3,
                                    onClick = { tab = 3 },
                                    icon = { Icon(Icons.Default.Tune, contentDescription = null) },
                                    label = { Text("Settings") },
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    Box(Modifier.fillMaxSize().padding(innerPadding)) {
                        when (tab) {
                            0 -> SwipeableLiveWallScreen(
                                settings = settings,
                                cameras = cameras,
                                events = events,
                                activeMotion = activeMotion,
                                reconnectEpoch = reconnectEpoch,
                                onSwitchSite = { vm.switchSite(it) },
                                onOpenSettings = { tab = 3 },
                                onToggleFavorite = { sId, cam -> vm.toggleFavoriteCamera(sId, cam) },
                                onOpenScrub = { sId, cam, ts -> vm.openScrub(sId, cam, ts) },
                                onOpenFullScreen = { sId, cam -> vm.openFullScreen(sId, cam) },
                            )
                            1 -> OutdoorSecurityScreen(
                                site = activeSite,
                                cameras = activeCams,
                                motion = activeMotion[activeSite.id].orEmpty(),
                                haState = activeHa,
                                reconnectEpoch = reconnectEpoch,
                                onOpenSettings = { tab = 3 },
                                onToggleAlarms = { vm.toggleAlarms(activeSite.id) },
                                onToggleFloodlights = { vm.toggleFloodlights(activeSite.id) },
                                onToggleIndoorLights = { vm.toggleIndoorLights(activeSite.id) },
                                onToggleLock = { vm.toggleLock(activeSite.id) },
                                onSpeakTts = { msg -> vm.speakCameraTts(activeSite.id, msg) },
                                onOpenScrub = { cam, ts -> vm.openScrub(activeSite.id, cam, ts) },
                                onOpenFullScreen = { cam -> vm.openFullScreen(activeSite.id, cam) },
                            )
                            2 -> AlertsInboxScreen(
                                settings = settings,
                                cameras = cameras,
                                onScrub = { sId, cam, ts -> vm.openScrub(sId, cam, ts) },
                                onMarkKnownAlert = { alert, lbl, plate, notify ->
                                    vm.markKnownFromAlert(alert, lbl, plate, notify)
                                },
                                onMarkKnownEvent = { ev, lbl, plate, notify ->
                                    vm.markKnownFromEvent(ev, lbl, plate, notify)
                                },
                                onToggleRetain = { ev, cb -> vm.toggleEventRetain(ev, cb) },
                                onDeleteEvent = { ev, cb -> vm.deleteEvent(ev, cb) },
                                onSnooze = { mins -> vm.snoozeAlerts(mins) },
                                onDismiss = { vm.dismissAlert(it) },
                                onDismissAll = { vm.dismissAllAlerts() },
                                onToast = { vm.showToast(it) },
                            )
                            3 -> SettingsScreen(
                                settings = settings,
                                cameras = cameras,
                                siteStats = siteStats,
                                onRefreshStats = { vm.refreshStats(it) },
                                onAddSite = { vm.addSite(it) },
                                onRemoveSite = { vm.removeSite(it) },
                                onSaveSite = { vm.updateSiteConfig(it) },
                                onToggleAutoTop = { vm.toggleAutoBringToTop() },
                                onToggleBiometric = { vm.toggleBiometricLock(it) },
                                onMoveCameraOrder = { sId, cam, delta -> vm.moveCameraOrder(sId, cam, delta) },
                                onTogglePrivacy = { sId, cam, feat, on -> vm.setCameraPrivacyToggle(sId, cam, feat, on) },
                                onImportConfig = { vm.importConfigJson(it) },
                                onUpdateNotif = { vm.updateNotifPrefs(it) },
                                onAddPlate = { p, l -> vm.addAllowedPlate(p, l) },
                                onRemovePlate = { vm.removeAllowedPlate(it) },
                                onCaptureParked = { sId, cam, lbl -> vm.captureParkedCar(sId, cam, lbl) },
                                onImportPhoto = { uri, lbl -> vm.importCarPhoto(uri, lbl) },
                                onRemoveCar = { vm.removeAllowedCar(it) },
                                onToast = { vm.showToast(it) },
                            )
                        }
                    }
                }
            }
        }

        if (toast != null && !isInPipMode) {
            Surface(
                color = Color(0xE61E293B),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 140.dp, start = 20.dp, end = 20.dp),
            ) {
                Text(text = toast!!, color = TextBright, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }
}
