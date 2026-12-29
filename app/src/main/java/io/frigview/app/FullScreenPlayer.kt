package io.frigview.app

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

@Composable
fun ZoomableBox(
    modifier: Modifier = Modifier,
    maxScale: Float = 5f,
    onDoubleTap: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val latestOnDoubleTap by rememberUpdatedState(onDoubleTap)

    Box(
        modifier = modifier
            .clipToBounds()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, maxScale)
                    scale = nextScale
                    offset = if (nextScale <= 1.02f) {
                        Offset.Zero
                    } else {
                        val maxX = (size.width * (nextScale - 1f)) / 2f
                        val maxY = (size.height * (nextScale - 1f)) / 2f
                        Offset(
                            (offset.x + pan.x).coerceIn(-maxX, maxX),
                            (offset.y + pan.y).coerceIn(-maxY, maxY),
                        )
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            latestOnDoubleTap?.invoke()
                        }
                    }
                )
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
            content = content,
        )
    }
}

@Composable
fun EventMarkedTimelineBar(
    windowStartSec: Long,
    windowDurationSec: Long,
    segments: List<RecordingSegment>,
    events: List<FrigateEvent>,
    currentEpochSec: Long,
    modifier: Modifier = Modifier,
    selectionStartSec: Long? = null,
    selectionEndSec: Long? = null,
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(16.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(CardDark)
    ) {
        val dur = windowDurationSec.coerceAtLeast(1L).toFloat()
        fun xOf(sec: Long): Float =
            (((sec - windowStartSec).toFloat() / dur).coerceIn(0f, 1f)) * size.width

        for (seg in segments) {
            val x1 = xOf(seg.startMs / 1000L)
            val x2 = xOf(seg.endMs / 1000L)
            if (x2 > x1) {
                drawRect(
                    color = ShadcnAccent,
                    topLeft = Offset(x1, 0f),
                    size = Size((x2 - x1).coerceAtLeast(2f), size.height),
                )
            }
        }
        for (ev in events) {
            val x1 = xOf(ev.startTime.toLong())
            val x2 = xOf(ev.endTime?.toLong() ?: (ev.startTime.toLong() + 10L))
            val color = when {
                ev.label == "person" -> AlarmRed
                ev.label in setOf("car", "truck", "motorcycle") -> WarnAmber
                else -> AccentCyan
            }
            drawRect(
                color = color,
                topLeft = Offset(x1, 0f),
                size = Size((x2 - x1).coerceAtLeast(4f), size.height),
            )
        }
        if (selectionStartSec != null && selectionEndSec != null) {
            val sx1 = xOf(minOf(selectionStartSec, selectionEndSec))
            val sx2 = xOf(maxOf(selectionStartSec, selectionEndSec))
            drawRect(
                color = AccentCyan.copy(alpha = 0.45f),
                topLeft = Offset(sx1, 0f),
                size = Size((sx2 - sx1).coerceAtLeast(4f), size.height),
            )
            drawRect(color = LiveGreen, topLeft = Offset(sx1, 0f), size = Size(3f, size.height))
            drawRect(color = WarnAmber, topLeft = Offset((sx2 - 3f).coerceAtLeast(0f), 0f), size = Size(3f, size.height))
        }
        val px = xOf(currentEpochSec)
        drawRect(
            color = Color.White,
            topLeft = Offset((px - 1.5f).coerceAtLeast(0f), 0f),
            size = Size(3f, size.height),
        )
    }
}

@Composable
fun FullScreenLiveOverlay(
    site: SiteConfig,
    camera: CameraInfo,
    reconnectEpoch: Int,
    isInPipMode: Boolean = false,
    onEnterPip: () -> Unit = {},
    features: Map<String, Boolean>,
    onSetFeature: (feature: String, enabled: Boolean) -> Unit,
    onOpenScrub: () -> Unit,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
    startTalking: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var useMainStream by remember(camera.id) { mutableStateOf(true) }
    var muted by remember(camera.id) { mutableStateOf(false) }
    var showPtz by remember(camera.id) { mutableStateOf(camera.hasPtz) }
    var showTts by remember(camera.id) { mutableStateOf(false) }
    var showPrivacy by remember(camera.id) { mutableStateOf(false) }
    var presets by remember(camera.id) { mutableStateOf<List<String>>(emptyList()) }
    var talking by remember(camera.id) { mutableStateOf(false) }
    val talkSession = remember(site.id, camera.id) { TwoWayTalkSession() }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            muted = false
            talking = true
            talkSession.start(scope, site, camera, onStatus = onToast, onEnded = { talking = false })
        } else {
            onToast("Allow the microphone to talk through a camera")
        }
    }

    DisposableEffect(talkSession) {
        onDispose { talkSession.stop() }
    }

    LaunchedEffect(site.id, camera.id) {
        if (camera.hasPtz) presets = FrigateApi.fetchPtzPresets(site, camera.id)
    }

    val streamName = if (useMainStream) camera.mainStream else camera.subStream

    // Pure edge-to-edge video when inside Android Picture-in-Picture window
    if (isInPipMode) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            LiveCameraPlayer(
                site = site,
                streamName = streamName,
                modifier = Modifier.fillMaxSize(),
                mute = muted,
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
                snapshotCameraId = camera.id,
            )
        }
        return
    }

    fun toggleTalk() {
        if (talking) {
            talkSession.stop()
            talking = false
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            muted = false
            talking = true
            talkSession.start(scope, site, camera, onStatus = onToast, onEnded = { talking = false })
        } else {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(Unit) { if (startTalking) toggleTalk() }

    val controlsContent: @Composable ColumnScope.() -> Unit = {
        if (showPtz) {
            val send = { cmd: String -> if (!FrigateApi.sendPtz(site, camera.id, cmd)) onToast("Not connected to Frigate yet") }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    HoldButton(Icons.Default.KeyboardArrowUp, "Move up", "MOVE_UP", send)
                    Row(horizontalArrangement = Arrangement.spacedBy(44.dp)) {
                        HoldButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Move left", "MOVE_LEFT", send)
                        HoldButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Move right", "MOVE_RIGHT", send)
                    }
                    HoldButton(Icons.Default.KeyboardArrowDown, "Move down", "MOVE_DOWN", send)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HoldButton(Icons.Default.ZoomIn, "Zoom in", "ZOOM_IN", send)
                    HoldButton(Icons.Default.ZoomOut, "Zoom out", "ZOOM_OUT", send)
                }
            }
            if (presets.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(presets) { preset -> UniFiFilterPill(friendlyLabel(preset), false) { send("preset_$preset") } }
                }
            }
        }

        if (showPrivacy) {
            Text("Frigate on this camera", color = TextMuted, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { FeaturePills(features, onSetFeature) }
        }

        if (showTts) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(SPEAK_PHRASES) { phrase ->
                    UniFiFilterPill(phrase, false) {
                        scope.launch {
                            val r = HomeAssistantApi.speakCameraTts(site, site.ttsScriptEntity, phrase)
                            onToast(if (r.isSuccess) "Sent to the camera speakers" else "Home Assistant couldn't play that")
                        }
                    }
                }
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { UniFiFilterPill(if (useMainStream) "HD" else "Low data", useMainStream) { useMainStream = !useMainStream } }
            if (camera.hasPtz) item { UniFiFilterPill("Move", showPtz) { showPtz = !showPtz } }
            item { UniFiFilterPill("Recording", showPrivacy) { showPrivacy = !showPrivacy } }
            if (site.hasHaConfigured() && site.ttsScriptEntity.isNotBlank()) item { UniFiFilterPill("Say", showTts) { showTts = !showTts } }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShButton("Look back", onOpenScrub, Modifier.weight(1f), ShVariant.Primary, Icons.Default.History)
            ShButton(
                if (talking) "Stop talking" else "Talk",
                { toggleTalk() },
                Modifier.weight(1f),
                if (talking) ShVariant.Destructive else ShVariant.Outline,
                Icons.Default.MicNone,
            )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            ShIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClose)
            ShIconButton(
                if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                if (muted) "Turn sound on" else "Turn sound off",
                { muted = !muted },
                tint = if (muted) TextMuted else TextBright,
            )
            ShIconButton(Icons.Default.PhotoCamera, "Save a photo", {
                scope.launch {
                    val r = MediaSaver.saveSnapshotToGallery(context, site, camera.id)
                    onToast(if (r.isSuccess) "Saved to Pictures/FrigView" else "Couldn't get a photo from Frigate")
                }
            })
            ShIconButton(Icons.Default.Share, "Share a photo", {
                scope.launch {
                    if (MediaSaver.shareSnapshot(context, site, camera.id).isFailure) onToast("Couldn't get a photo from Frigate")
                }
            })
            ShIconButton(Icons.Default.PictureInPictureAlt, "Floating video", onEnterPip)
        }
    }

    if (isLandscape) {
        // Landscape Thumb-Edge Layout: video fills left full-height, controls dock on right thumb edge
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                ZoomableBox(modifier = Modifier.fillMaxSize()) {
                    LiveCameraPlayer(
                        site = site,
                        streamName = streamName,
                        modifier = Modifier.fillMaxSize(),
                        mute = muted,
                        fillCrop = false,
                        reconnectEpoch = reconnectEpoch,
                        snapshotCameraId = camera.id,
                    )
                }
                PictureTag(camera.label, Modifier.align(Alignment.TopStart).padding(12.dp), dot = LiveGreen)
            }
            Column(
                modifier = Modifier
                    .width(290.dp)
                    .fillMaxHeight()
                    .background(BgDark)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
                content = controlsContent,
            )
        }
    } else {
        // Portrait One-Handed Bottom-Thumb Layout: video sits strictly ABOVE controls so PTZ never overlaps the feed
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color.Black)
            ) {
                ZoomableBox(modifier = Modifier.fillMaxSize()) {
                    LiveCameraPlayer(
                        site = site,
                        streamName = streamName,
                        modifier = Modifier.fillMaxSize(),
                        mute = muted,
                        fillCrop = false,
                        reconnectEpoch = reconnectEpoch,
                        snapshotCameraId = camera.id,
                    )
                }
                PictureTag(camera.label, Modifier.align(Alignment.TopStart).padding(12.dp), dot = LiveGreen)
            }
            ShDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PanelDark)
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = controlsContent,
            )
        }
    }
}

/** Frigate's own switches for a camera. Disabled until Frigate has said what they are set to. */
@Composable
fun FeaturePills(features: Map<String, Boolean>, onSetFeature: (String, Boolean) -> Unit) {
    listOf("detect" to "Detect", "recordings" to "Record", "snapshots" to "Snapshots").forEach { (feature, name) ->
        val on = features[feature]
        UniFiFilterPill("$name ${when (on) { true -> "on"; false -> "off"; null -> "?" }}", on == true, enabled = on != null) {
            onSetFeature(feature, on != true)
        }
    }
}

/** The camera keeps moving until it is told to stop, so this moves while held and stops on release. */
@Composable
private fun HoldButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, command: String, send: (String) -> Unit) {
    val latestSend by rememberUpdatedState(send)
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(CardDark)
            .pointerInput(command) {
                detectTapGestures(onPress = {
                    latestSend(command)
                    try {
                        tryAwaitRelease()
                    } finally {
                        latestSend("STOP")
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = TextBright, modifier = Modifier.size(24.dp)) }
}
