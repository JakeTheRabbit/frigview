package io.frigview.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class MainActivity : FragmentActivity() {
    private val vm: MainViewModel by viewModels()
    private val isInPipModeState = MutableStateFlow(false)
    private val isUnlockedState = MutableStateFlow(true)
    private var hiddenAtMs = 0L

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
            val unlocked by isUnlockedState.collectAsState()
            val isInPip by isInPipModeState.collectAsState()

            LaunchedEffect(unlocked) {
                if (!unlocked && SettingsRepository.settings.value.biometricLockEnabled) {
                    triggerBiometric()
                }
            }

            FrigViewTheme {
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

    override fun onStart() {
        super.onStart()
        val locked = SettingsRepository.settings.value.biometricLockEnabled
        if (locked && hiddenAtMs > 0L && SystemClock.elapsedRealtime() - hiddenAtMs > RELOCK_AFTER_MS) {
            isUnlockedState.value = false
        }
        // Keep camera pictures out of the recent apps list while the app lock is on.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!locked)
    }

    override fun onStop() {
        super.onStop()
        hiddenAtMs = SystemClock.elapsedRealtime()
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
            vm.showToast("This phone can't show a floating video")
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

/** Long enough to pick a photo or answer a prompt without unlocking again. */
private const val RELOCK_AFTER_MS = 15_000L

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
    val cameraFeatures by vm.cameraFeatures.collectAsState()

    var tab by remember { mutableIntStateOf(0) }
    val activeSite = settings.activeSite()
    val activeCams = cameras[activeSite.id].orEmpty()
    val activeHa = haState[activeSite.id] ?: HaSecuritySnapshot()
    val activeAlertCount = remember(settings.pendingAlerts, activeSite.id) {
        settings.pendingAlerts.count { it.siteId == activeSite.id }
    }

    // Lifecycle-aware power management: pause polling & release parked decoders rapidly on background.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) }.distinctUntilChanged().collectLatest { inFront ->
            vm.setForeground(inFront)
            if (!inFront) {
                delay(3_000)
                LivePlayers.stopAll()
            }
        }
    }
    LaunchedEffect(tab) {
        vm.setActiveTab(tab)
        if (tab !in setOf(0, 1)) LivePlayers.stopAll()
    }
    DisposableEffect(Unit) { onDispose { LivePlayers.stopAll() } }

    BackHandler(enabled = fullScreenTarget != null || scrubTarget != null || tab != 0) {
        when {
            fullScreenTarget != null -> vm.closeFullScreen()
            scrubTarget != null -> vm.closeScrub()
            else -> tab = 0
        }
    }

    Box(Modifier.fillMaxSize().background(BgDark)) {
        when {
            fullScreenTarget != null -> {
                val f = fullScreenTarget!!
                val fSite = SettingsRepository.siteConfig(f.siteId)
                val fCam = cameras[f.siteId]?.firstOrNull { it.id == f.camera }
                    ?: CameraInfo(f.camera, friendlyCameraName(f.camera), "${f.camera}_sub", "${f.camera}_main", true)
                FullScreenLiveOverlay(
                    site = fSite,
                    camera = fCam,
                    reconnectEpoch = reconnectEpoch,
                    isInPipMode = isInPipMode,
                    onEnterPip = onEnterPip,
                    startTalking = f.talk,
                    features = cameraFeatures["${f.siteId}:${f.camera}"].orEmpty(),
                    onSetFeature = { feature, on -> vm.setCameraFeature(f.siteId, f.camera, feature, on) },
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
                    onSelectCamera = { cam, epochSec -> vm.openScrub(t.siteId, cam, epochSec) },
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
                    topBar = {
                        AppHeader(
                            title = listOf("FrigView", "Home", "Review", "Settings")[tab],
                            settings = settings,
                            online = online,
                            onSwitchSite = { vm.switchSite(it) },
                            onToggleMode = {
                                vm.setSecurityMode(if (settings.securityMode == SecurityMode.DAY) SecurityMode.NIGHT else SecurityMode.DAY)
                            },
                        )
                    },
                    bottomBar = { BottomNav(tab, activeAlertCount) { tab = it } },
                ) { innerPadding ->
                    Box(Modifier.fillMaxSize().padding(innerPadding)) {
                        when (tab) {
                            0 -> SwipeableLiveWallScreen(
                                settings = settings,
                                cameras = cameras,
                                events = events,
                                activeMotion = activeMotion,
                                haState = haState,
                                reconnectEpoch = reconnectEpoch,
                                onSwitchSite = { vm.switchSite(it) },
                                onCycleGrid = { vm.setGridColumns(settings.gridColumns % 3 + 1) },
                                onToggleEco = { vm.toggleEcoMode() },
                                onRefresh = { vm.refreshAllSites() },
                                onOpenSettings = { tab = 3 },
                                onOpenReview = { tab = 2 },
                                onToggleFloodlights = { vm.toggleFloodlights(it) },
                                onToggleAlarms = { vm.toggleAlarms(it) },
                                onToggleFavorite = { sId, cam -> vm.toggleFavoriteCamera(sId, cam) },
                                onToggleHideCamera = { sId, cam -> vm.toggleCameraHidden(sId, cam) },
                                onShowAllCameras = { sId -> vm.showAllCameras(sId) },
                                onDismissAlert = { vm.dismissAlert(it) },
                                onTalk = { sId, cam -> vm.openFullScreen(sId, cam, talk = true) },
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
                                onSaveSite = { vm.updateSiteConfig(it) },
                                onSaveHomeLayout = { order, sizes -> vm.saveHomeLayout(activeSite.id, order, sizes) },
                                onToggleAlarms = { vm.toggleAlarms(activeSite.id) },
                                onToggleFloodlights = { vm.toggleFloodlights(activeSite.id) },
                                onToggleCameraLight = { cam -> vm.toggleCameraLight(activeSite.id, cam) },
                                onToggleCameraSiren = { cam -> vm.toggleCameraSiren(activeSite.id, cam) },
                                onSetLock = { lock, second -> vm.setLock(activeSite.id, lock, secondDoor = second) },
                                onSpeakTts = { msg -> vm.speakCameraTts(activeSite.id, msg) },
                                onToast = { vm.showToast(it) },
                                onOpenScrub = { cam, ts -> vm.openScrub(activeSite.id, cam, ts) },
                                onOpenFullScreen = { cam -> vm.openFullScreen(activeSite.id, cam) },
                            )
                            2 -> ReviewScreen(
                                settings = settings,
                                cameras = activeCams,
                                onScrub = { sId, cam, ts -> vm.openScrub(sId, cam, ts) },
                                onMarkKnownAlert = vm::markKnownFromAlert,
                                onMarkKnownEvent = vm::markKnownFromEvent,
                                onToggleRetain = { ev, cb -> vm.toggleEventRetain(ev, cb) },
                                onDeleteEvent = { ev, cb -> vm.deleteEvent(ev, cb) },
                                onSnooze = { mins -> vm.snoozeAlerts(mins) },
                                onSilenceCamera = { sId, cam, mins -> vm.silenceCamera(sId, cam, mins) },
                                onDismiss = { vm.dismissAlert(it) },
                                onDismissAll = { vm.dismissAllAlerts(activeSite.id) },
                                onToast = { vm.showToast(it) },
                            )
                            3 -> SettingsScreen(
                                settings = settings,
                                cameras = cameras,
                                cameraFeatures = cameraFeatures,
                                siteStats = siteStats,
                                onRefreshStats = { vm.refreshStats(it) },
                                onAddSite = { vm.addSite(it) },
                                onRemoveSite = { vm.removeSite(it) },
                                onSaveSite = { vm.updateSiteConfig(it) },
                                onToggleAutoTop = { vm.toggleAutoBringToTop() },
                                onToggleBiometric = { vm.toggleBiometricLock(it) },
                                onMoveCameraOrder = { sId, cam, delta -> vm.moveCameraOrder(sId, cam, delta) },
                                onToggleHideCamera = { sId, cam -> vm.toggleCameraHidden(sId, cam) },
                                onSetFeature = { sId, cam, feat, on -> vm.setCameraFeature(sId, cam, feat, on) },
                                onImportConfig = { vm.importConfigJson(it) },
                                onUpdateNotif = { vm.updateNotifPrefs(it) },
                                onSilenceCamera = { sId, cam, mins -> vm.silenceCamera(sId, cam, mins) },
                                onAddPlate = { p, l -> vm.addAllowedPlate(p, l) },
                                onRemovePlate = { vm.removeAllowedPlate(it) },
                                onCaptureParked = { sId, cam, lbl -> vm.captureParkedCar(sId, cam, lbl) },
                                onImportPhoto = { uri, lbl, plate -> vm.importCarPhoto(uri, lbl, plate) },
                                onRemoveCar = { vm.removeAllowedCar(it) },
                                onToast = { vm.showToast(it) },
                            )
                        }
                    }
                }
            }
        }

        toast?.let { msg ->
            if (!isInPipMode) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 84.dp, start = 20.dp, end = 20.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(
                            start = 16.dp,
                            end = if (msg.actionLabel != null) 8.dp else 16.dp,
                            top = 10.dp,
                            bottom = 10.dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = msg.text,
                            color = TextBright,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (msg.actionLabel != null && msg.onAction != null) {
                            Text(
                                text = msg.actionLabel,
                                color = LiveGreen,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { msg.onAction.invoke() }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomNav(tab: Int, alertCount: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().background(PanelDark)) {
        ShDivider()
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp)) {
            listOf(
                Triple(0, Icons.Outlined.Videocam, "Live"),
                Triple(2, Icons.Outlined.Notifications, "Review"),
                Triple(1, Icons.Outlined.Home, "Home"),
                Triple(3, Icons.Outlined.Settings, "Settings"),
            ).forEach { (idx, icon, label) ->
                val tint = if (tab == idx) TextBright else TextMuted
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Tab) { onSelect(idx) }
                        .padding(vertical = 8.dp),
                ) {
                    BadgedBox(
                        badge = {
                            if (idx == 2 && alertCount > 0) Badge(containerColor = AlarmRed, contentColor = BgDark) { Text("$alertCount") }
                        },
                    ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp)) }
                    Text(label, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
