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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
                onPrimary = PrimaryFg,
                secondary = ShadcnAccent,
                onSecondary = TextBright,
                background = BgDark,
                surface = PanelDark,
                surfaceVariant = CardDark,
                onBackground = TextBright,
                onSurface = TextBright,
                onSurfaceVariant = TextMuted,
                outline = UniFiHairline,
                error = AlarmRed,
                onError = Color.White,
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
                    isInPipMode = isInPipMode,
                    onEnterPip = onEnterPip,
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
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(BgDark)
                                .navigationBarsPadding()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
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

                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = PanelDark,
                                border = BorderStroke(1.dp, UniFiHairline),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val navItems = listOf(
                                        Triple(0, Icons.Default.GridView, "Live"),
                                        Triple(2, Icons.Default.AutoAwesome, "Detect"),
                                        Triple(1, Icons.Default.Security, "HA"),
                                        Triple(3, Icons.Default.Tune, "Setup"),
                                    )
                                    navItems.forEach { (idx, icon, label) ->
                                        val selected = tab == idx
                                        val tint = if (selected) TextBright else TextMuted
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(7.dp))
                                                .background(if (selected) ShadcnAccent else Color.Transparent)
                                                .clickable { tab = idx }
                                                .padding(vertical = 6.dp),
                                        ) {
                                            if (idx == 2 && settings.pendingAlerts.isNotEmpty()) {
                                                BadgedBox(
                                                    badge = {
                                                        Badge(containerColor = AlarmRed, contentColor = Color.White) {
                                                            Text("${settings.pendingAlerts.size}")
                                                        }
                                                    }
                                                ) { Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp)) }
                                            } else {
                                                Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
                                            }
                                            Text(
                                                text = label,
                                                fontSize = 10.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = tint,
                                            )
                                        }
                                    }
                                }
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
                                siteStats = siteStats,
                                haState = haState,
                                online = online,
                                reconnectEpoch = reconnectEpoch,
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
                                onOpenSettings = { tab = 3 },
                                onOpenDetectTab = { tab = 2 },
                                onToggleFloodlights = { vm.toggleFloodlights(it) },
                                onToggleAlarms = { vm.toggleAlarms(it) },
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
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 128.dp, start = 20.dp, end = 20.dp),
            ) {
                Text(
                    text = toast!!,
                    color = TextBright,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}
