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
            .pointerInput(onDoubleTap) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            onDoubleTap?.invoke()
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
            .background(Color(0xFF1B2130))
    ) {
        val dur = windowDurationSec.coerceAtLeast(1L).toFloat()
        fun xOf(sec: Long): Float =
            (((sec - windowStartSec).toFloat() / dur).coerceIn(0f, 1f)) * size.width

        for (seg in segments) {
            val x1 = xOf(seg.startTime)
            val x2 = xOf(seg.endTime)
            if (x2 > x1) {
                drawRect(
                    color = Color(0xFF3E4C63),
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
    onTogglePrivacy: (feature: String, enabled: Boolean) -> Unit = { _, _ -> },
    onOpenScrub: () -> Unit,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var useMainStream by remember(camera.id) { mutableStateOf(true) }
    var muted by remember(camera.id) { mutableStateOf(false) }
    var showPtz by remember(camera.id) { mutableStateOf(camera.hasPtz) }
    var showTts by remember(camera.id) { mutableStateOf(false) }
    var showPrivacy by remember(camera.id) { mutableStateOf(false) }
    var detectOn by remember(camera.id) { mutableStateOf(true) }
    var recordOn by remember(camera.id) { mutableStateOf(true) }
    var snapsOn by remember(camera.id) { mutableStateOf(true) }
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
            onToast("Microphone permission required for two-way audio")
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
            )
        }
        return
    }

    val controlsContent: @Composable ColumnScope.() -> Unit = {
        if (showPtz) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PtzBtn(Icons.Default.KeyboardArrowUp) { scope.launch { FrigateApi.sendPtz(site, camera.id, "MOVE_UP") } }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PtzBtn(Icons.AutoMirrored.Filled.KeyboardArrowLeft) { scope.launch { FrigateApi.sendPtz(site, camera.id, "MOVE_LEFT") } }
                        PtzBtn(Icons.Default.Stop) { scope.launch { FrigateApi.sendPtz(site, camera.id, "STOP") } }
                        PtzBtn(Icons.AutoMirrored.Filled.KeyboardArrowRight) { scope.launch { FrigateApi.sendPtz(site, camera.id, "MOVE_RIGHT") } }
                    }
                    PtzBtn(Icons.Default.KeyboardArrowDown) { scope.launch { FrigateApi.sendPtz(site, camera.id, "MOVE_DOWN") } }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(onClick = { scope.launch { FrigateApi.sendPtz(site, camera.id, "ZOOM_IN") } }) {
                        Icon(Icons.Default.ZoomIn, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("+", fontSize = 12.sp)
                    }
                    FilledTonalButton(onClick = { scope.launch { FrigateApi.sendPtz(site, camera.id, "ZOOM_OUT") } }) {
                        Icon(Icons.Default.ZoomOut, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("-", fontSize = 12.sp)
                    }
                }
            }
            if (presets.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(presets) { preset ->
                        AssistChip(
                            onClick = {
                                scope.launch {
                                    val ok = FrigateApi.sendPtz(site, camera.id, "preset/$preset")
                                    onToast(if (ok) "PTZ -> $preset" else "PTZ preset failed")
                                }
                            },
                            label = { Text(preset, fontSize = 11.sp, color = TextBright) },
                        )
                    }
                }
            }
        }

        if (showPrivacy) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = detectOn,
                        onClick = { detectOn = !detectOn; onTogglePrivacy("detect", detectOn) },
                        label = { Text("Detect: ${if (detectOn) "ON" else "OFF"}", fontSize = 11.sp) },
                    )
                }
                item {
                    FilterChip(
                        selected = recordOn,
                        onClick = { recordOn = !recordOn; onTogglePrivacy("recordings", recordOn) },
                        label = { Text("Record: ${if (recordOn) "ON" else "OFF"}", fontSize = 11.sp) },
                    )
                }
                item {
                    FilterChip(
                        selected = snapsOn,
                        onClick = { snapsOn = !snapsOn; onTogglePrivacy("snapshots", snapsOn) },
                        label = { Text("Snaps: ${if (snapsOn) "ON" else "OFF"}", fontSize = 11.sp) },
                    )
                }
            }
        }

        if (showTts && site.haToken.isNotBlank() && site.ttsScriptEntity.isNotBlank()) {
            val phrases = listOf("Can I help you?", "Please leave delivery at the door.", "You are being recorded.")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(phrases) { phrase ->
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                val r = HomeAssistantApi.speakCameraTts(site.haUrl, site.haToken, site.ttsScriptEntity, phrase)
                                onToast(if (r.isSuccess) "Spoke via cameras" else "TTS failed")
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Default.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(phrase, fontSize = 11.sp)
                    }
                }
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Button(
                    onClick = onOpenScrub,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = PrimaryFg),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Scrub", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
            }
            item {
                Button(
                    onClick = {
                        if (talking) {
                            talkSession.stop()
                            talking = false
                            onToast("Two-way talk stopped")
                        } else {
                            val hasPerm = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasPerm) {
                                muted = false
                                talking = true
                                talkSession.start(scope, site, camera, onStatus = onToast, onEnded = { talking = false })
                            } else {
                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (talking) AlarmRed else CardDark,
                        contentColor = TextBright,
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = if (talking) Icons.Default.Mic else Icons.Default.MicNone,
                        contentDescription = "Two-way talk",
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (talking) "Talking…" else "Talk", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
            if (camera.hasPtz) {
                item {
                    FilledTonalButton(onClick = { showPtz = !showPtz }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                        Icon(Icons.Default.ControlCamera, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("PTZ", fontSize = 11.sp)
                    }
                }
            }
            item {
                FilledTonalButton(onClick = { showPrivacy = !showPrivacy }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    Icon(Icons.Default.PrivacyTip, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Privacy", fontSize = 11.sp)
                }
            }
            if (site.haToken.isNotBlank() && site.ttsScriptEntity.isNotBlank()) {
                item {
                    FilledTonalButton(onClick = { showTts = !showTts }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                        Icon(Icons.Default.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Speak", fontSize = 11.sp)
                    }
                }
            }
            item {
                FilledTonalButton(
                    onClick = { useMainStream = !useMainStream },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (useMainStream) AccentCyan else CardDark,
                        contentColor = if (useMainStream) PrimaryFg else TextBright,
                    ),
                ) { Text(if (useMainStream) "HD" else "SUB", fontWeight = FontWeight.SemiBold, fontSize = 11.sp) }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Back", fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = onEnterPip, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.Default.PictureInPictureAlt, contentDescription = "Picture-in-Picture", tint = AccentCyan)
                }
                IconButton(onClick = { muted = !muted }, modifier = Modifier.size(38.dp)) {
                    Icon(
                        imageVector = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Audio",
                        tint = if (muted) TextMuted else LiveGreen,
                    )
                }
                IconButton(
                    onClick = {
                        scope.launch {
                            val r = MediaSaver.saveSnapshotToGallery(context, site, camera.id)
                            onToast(if (r.isSuccess) "Saved snapshot to Pictures/FrigView" else "Snapshot failed")
                        }
                    },
                    modifier = Modifier.size(38.dp),
                ) { Icon(Icons.Default.PhotoCamera, contentDescription = "Save Snapshot", tint = Color.White) }
                IconButton(
                    onClick = {
                        scope.launch {
                            val r = MediaSaver.shareSnapshot(context, site, camera.id)
                            if (r.isFailure) onToast("Share failed")
                        }
                    },
                    modifier = Modifier.size(38.dp),
                ) { Icon(Icons.Default.Share, contentDescription = "Share", tint = Color.White) }
            }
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
                    )
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x990A0C10))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(LiveGreen))
                    Text(camera.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text("${site.name} · ${if (useMainStream) "HD" else "SUB"}", color = TextMuted, fontSize = 11.sp)
                }
            }
            Column(
                modifier = Modifier
                    .width(260.dp)
                    .fillMaxHeight()
                    .background(Color(0xE60A0C10))
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                content = controlsContent,
            )
        }
    } else {
        // Portrait One-Handed Bottom-Thumb Layout
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            ZoomableBox(modifier = Modifier.fillMaxSize()) {
                LiveCameraPlayer(
                    site = site,
                    streamName = streamName,
                    modifier = Modifier.fillMaxSize(),
                    mute = muted,
                    fillCrop = false,
                    reconnectEpoch = reconnectEpoch,
                )
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x990A0C10))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(LiveGreen))
                Text(camera.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text("${site.name} · ${if (useMainStream) "HD" else "SUB"}", color = TextMuted, fontSize = 11.sp)
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xCC0A0C10))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = controlsContent,
            )
        }
    }
}

@Composable
private fun PtzBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        shape = CircleShape,
        modifier = Modifier.size(38.dp),
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xCC1E293B), contentColor = Color.White),
    ) { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) }
}
