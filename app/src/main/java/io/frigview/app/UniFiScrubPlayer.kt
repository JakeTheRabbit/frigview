package io.frigview.app

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun computeWindowForEpoch(targetSec: Long, durationSec: Long = 3600L): Pair<Long, Long> {
    val nowSec = System.currentTimeMillis() / 1000L
    val clampedTarget = targetSec.coerceAtMost(nowSec - 5L)
    val endSec = if (nowSec - clampedTarget <= 600L) {
        nowSec
    } else {
        minOf(nowSec, clampedTarget + durationSec / 2L)
    }
    val startSec = (endSec - durationSec).coerceAtLeast(0L)
    return startSec to endSec
}

/**
 * Fast, Butter-Smooth Simultaneous Split Live + Precision Scrub Player:
 * - Default mode: SPLIT (Recorded Scrub TOP + Simultaneous Live BOTTOM)
 * - Accurate wall-clock <-> Frigate HLS segment mapping (never drifts across gaps or future time)
 * - 180ms throttled CLOSEST_SYNC seeking during drag + EXACT seek on release
 * - Instant Date & Time Picker (Day + 24h Hour Grid + Minute Slider)
 * - Effortless backwards tracking (-15m / -1m / -10s / ‹ 1f) with automatic window shifting
 * - Zoomable 1h -> 5s Frame Waveform Timeline with draggable IN/OUT handles & Export MP4 (Audio ON/OFF)
 */
@OptIn(UnstableApi::class)
@Composable
fun SplitScrubOverlay(
    target: ScrubTarget,
    site: SiteConfig,
    cameras: List<CameraInfo>,
    haState: HaSecuritySnapshot,
    reconnectEpoch: Int,
    isInPipMode: Boolean = false,
    onEnterPip: () -> Unit = {},
    onSelectCamera: (String) -> Unit,
    onOpenFullScreen: (String) -> Unit,
    onToggleAlarms: () -> Unit,
    onToggleFloodlights: () -> Unit,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val windowDurationSec = 3600L

    // Initial window ALWAYS ends <= NOW so 100% of timeline is real past footage!
    val initWindow = remember(target) { computeWindowForEpoch(target.centerEpochSec, windowDurationSec) }
    var windowStart by remember(target) { mutableStateOf(initWindow.first) }
    var windowEnd by remember(target) { mutableStateOf(initWindow.second) }

    // Default to Simultaneous SPLIT (Scrub TOP + Live BOTTOM) as requested!
    var splitMode by remember { mutableStateOf(true) }
    var multiCamSync by remember { mutableStateOf(false) }
    var showDateTimePicker by remember { mutableStateOf(false) }
    var vodMuted by remember { mutableStateOf(true) }

    var segments by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf<List<RecordingSegment>>(emptyList()) }
    var windowEvents by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    var segmentsLoaded by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf(false) }

    // Single source of truth for wall-clock playhead time (epoch ms)
    var currentEpochMs by remember(target) {
        mutableStateOf(target.centerEpochSec.coerceIn(initWindow.first, initWindow.second) * 1000L)
    }
    var dragging by remember { mutableStateOf(false) }
    var lastLiveSeekWallMs by remember { mutableLongStateOf(0L) }
    var vodBuffering by remember { mutableStateOf(true) }
    var vodError by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }

    var zoomIndex by remember { mutableIntStateOf(0) }
    var zoomCenterEpochMs by remember(target) { mutableStateOf(currentEpochMs) }

    var exportStartMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportEndMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportIncludeAudio by remember { mutableStateOf(true) }

    // Fetch segments + events & ensure Frigate auth cookie/token is fresh before/during VOD playback
    LaunchedEffect(site.id, target.camera, windowStart, windowEnd) {
        segmentsLoaded = false
        FrigateApi.ensureLogin(site)
        segments = FrigateApi.fetchSegments(site, target.camera, windowStart, windowEnd)
        windowEvents = FrigateApi.fetchEventsInRange(site, target.camera, windowStart, windowEnd).sortedBy { it.startTime }
        segmentsLoaded = true
    }

    val initialVodSeekMs = ((currentEpochMs - windowStart * 1000L).coerceIn(0L, (windowEnd - windowStart) * 1000L))
    val vodPlayer = remember(site.id, target.camera, windowStart, windowEnd, vodMuted) {
        buildVodPlayer(context, site, target.camera, windowStart, windowEnd, initialVodSeekMs, muteAudio = vodMuted)
    }

    // Re-seek accurately once segments arrive so gap-compressed Frigate HLS lands on exact wall clock!
    LaunchedEffect(segmentsLoaded, vodPlayer) {
        if (segmentsLoaded && segments.isNotEmpty() && !dragging) {
            val mapped = epochMsToVodMs(currentEpochMs, windowStart, segments, vodPlayer.duration)
            vodPlayer.seekTo(mapped)
        }
    }

    // Monitor buffering & playback errors cleanly
    DisposableEffect(vodPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                vodBuffering = (state == Player.STATE_BUFFERING)
                if (state == Player.STATE_READY) vodError = null
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                vodBuffering = false
                vodError = "No recording or stream error"
            }
        }
        vodPlayer.addListener(listener)
        onDispose {
            vodPlayer.removeListener(listener)
            vodPlayer.release()
        }
    }

    // Optional Multi-Cam Sync players
    val syncCameras = remember(cameras, target.camera, multiCamSync) {
        if (!multiCamSync) emptyList()
        else {
            val others = cameras.filter { it.id != target.camera && it.isOutdoor }.ifEmpty { cameras.filter { it.id != target.camera } }
            others.take(3).map { it.id }
        }
    }
    val extraSyncPlayers = remember(site.id, syncCameras, windowStart, windowEnd) {
        syncCameras.map { camId ->
            camId to buildVodPlayer(context, site, camId, windowStart, windowEnd, initialVodSeekMs, muteAudio = true)
        }
    }
    DisposableEffect(extraSyncPlayers) { onDispose { extraSyncPlayers.forEach { it.second.release() } } }

    // Two-way audio session
    var talking by remember(target.camera) { mutableStateOf(false) }
    val talkSession = remember(site.id, target.camera) { TwoWayTalkSession() }
    val activeCamInfo = cameras.firstOrNull { it.id == target.camera }
        ?: CameraInfo(target.camera, friendlyCameraName(target.camera), "${target.camera}_sub", target.camera, true)

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            talking = true
            talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
        } else onToast("Microphone permission required for two-way audio")
    }
    DisposableEffect(talkSession) { onDispose { talkSession.stop() } }

    // Poll playhead position when NOT dragging (converts VOD pos -> exact wall-clock epochMs)
    LaunchedEffect(vodPlayer, segments) {
        while (true) {
            if (!dragging && vodPlayer.playbackState == Player.STATE_READY) {
                val pos = vodPlayer.currentPosition.coerceAtLeast(0L)
                currentEpochMs = vodMsToEpochMs(pos, windowStart, segments)
                isPlaying = vodPlayer.isPlaying
                if (zoomIndex == 0) zoomCenterEpochMs = currentEpochMs
            }
            delay(200)
        }
    }

    /**
     * Jumps cleanly to any wall-clock `epochMs`.
     * - If outside [windowStart, windowEnd], seamlessly shifts the 1-hour window so backwards tracking NEVER hits a wall!
     * - While dragging, throttles actual ExoPlayer seeks to every 180ms with CLOSEST_SYNC for butter-smooth preview.
     * - On release or button tap, uses EXACT seek.
     */
    fun jumpToEpochMs(epochMs: Long, isDrag: Boolean) {
        val nowMs = System.currentTimeMillis()
        val clampedEpochMs = epochMs.coerceAtMost(nowMs - 3000L).coerceAtLeast(0L)
        currentEpochMs = clampedEpochMs
        val epochSec = clampedEpochMs / 1000L

        // Seamlessly shift the 1-hour window if user tracked past left or right boundary!
        if (!isDrag && (epochSec < windowStart + 2L || epochSec > windowEnd - 2L)) {
            val (ns, ne) = computeWindowForEpoch(epochSec, windowDurationSec)
            windowStart = ns
            windowEnd = ne
            zoomIndex = 0
            zoomCenterEpochMs = clampedEpochMs
            return
        }

        val nowWall = System.currentTimeMillis()
        if (isDrag && nowWall - lastLiveSeekWallMs < 180L) {
            return
        }
        lastLiveSeekWallMs = nowWall

        val vodMs = epochMsToVodMs(clampedEpochMs, windowStart, segments, vodPlayer.duration)
        vodPlayer.setSeekParameters(if (isDrag) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
        vodPlayer.seekTo(vodMs)
        extraSyncPlayers.forEach {
            it.second.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            it.second.seekTo(vodMs)
        }
    }

    fun setAllPlaying(play: Boolean) {
        isPlaying = play
        if (play) { vodPlayer.play(); extraSyncPlayers.forEach { it.second.play() } }
        else { vodPlayer.pause(); extraSyncPlayers.forEach { it.second.pause() } }
    }

    fun setAllSpeed(nextSpeed: Float) {
        speed = nextSpeed
        vodPlayer.playbackParameters = PlaybackParameters(nextSpeed)
        extraSyncPlayers.forEach { it.second.playbackParameters = PlaybackParameters(nextSpeed) }
    }

    val currentEpochSec = currentEpochMs / 1000L
    val viewSpanMs = SCRUB_ZOOM_SPANS_MS[zoomIndex].first
    val zoomLabel = SCRUB_ZOOM_SPANS_MS[zoomIndex].second
    val windowStartMs = windowStart * 1000L
    val windowEndMs = windowEnd * 1000L
    val viewStartMs = if (zoomIndex == 0) windowStartMs else {
        (zoomCenterEpochMs - viewSpanMs / 2L)
            .coerceIn(windowStartMs, (windowEndMs - viewSpanMs).coerceAtLeast(windowStartMs))
    }

    if (isInPipMode) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            LiveCameraPlayer(
                site = site,
                streamName = activeCamInfo.subStream,
                modifier = Modifier.fillMaxSize(),
                mute = true,
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
            )
        }
        return
    }

    val scrubControls: @Composable ColumnScope.() -> Unit = {
        // 0. shadcn Bottom-Thumb Navigation & View Mode Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(CardDark)
                    .border(1.dp, UniFiHairline, RoundedCornerShape(7.dp))
                    .clickable { onClose() }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextBright, modifier = Modifier.size(14.dp))
                Text("Back", color = TextBright, fontWeight = FontWeight.Medium, fontSize = 11.5.sp)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                VideoGlassPill("Split", splitMode && !multiCamSync) { splitMode = !splitMode; if (splitMode) multiCamSync = false }
                VideoGlassPill("Sync 4x", multiCamSync) { multiCamSync = !multiCamSync }
                VideoGlassPill("Full", false) { onOpenFullScreen(target.camera) }
                VideoGlassPill("PiP", false) { onEnterPip() }
            }
        }

        // 1. Timeline Zoom + Frame Step + Audio Export Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable {
                        if (zoomIndex > 0) { zoomCenterEpochMs = currentEpochMs; zoomIndex-- }
                    },
                ) { Text(" − ", color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)) }

                Surface(
                    color = AccentCyan,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.clickable {
                        zoomCenterEpochMs = currentEpochMs
                        zoomIndex = (zoomIndex + 1) % SCRUB_ZOOM_SPANS_MS.size
                    },
                ) { Text(zoomLabel, color = PrimaryFg, fontWeight = FontWeight.SemiBold, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) }

                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable {
                        if (zoomIndex < SCRUB_ZOOM_SPANS_MS.lastIndex) { zoomCenterEpochMs = currentEpochMs; zoomIndex++ }
                    },
                ) { Text(" + ", color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable { setAllPlaying(false); jumpToEpochMs(currentEpochMs - 100L, false) },
                ) { Text("‹ 1f", color = TextBright, fontWeight = FontWeight.Medium, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)) }

                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable { setAllPlaying(false); jumpToEpochMs(currentEpochMs + 100L, false) },
                ) { Text("1f ›", color = TextBright, fontWeight = FontWeight.Medium, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)) }

                Surface(
                    color = if (exportIncludeAudio) CardDark else DestructiveBg,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, if (exportIncludeAudio) UniFiHairline else AlarmRed.copy(alpha = 0.55f)),
                    modifier = Modifier.clickable { exportIncludeAudio = !exportIncludeAudio },
                ) {
                    Text(
                        text = if (exportIncludeAudio) "Audio ON" else "No Audio",
                        color = if (exportIncludeAudio) TextBright else Color.White,
                        fontWeight = FontWeight.Medium,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
        }

        // 2. UniFi Precision Waveform Timeline + Draggable IN/OUT Handles
        PrecisionScrubTimeline(
            viewStartMs = viewStartMs,
            viewSpanMs = viewSpanMs,
            currentEpochMs = currentEpochMs,
            segments = segments,
            events = windowEvents,
            selectionStartMs = exportStartMs,
            selectionEndMs = exportEndMs,
            onScrubToMs = { epochMs, isDrag ->
                dragging = isDrag
                jumpToEpochMs(epochMs, isDrag)
            },
            onDragStartHandleMs = { epochMs ->
                val clamped = epochMs.coerceIn(windowStartMs, windowEndMs)
                exportStartMs = clamped
                if (exportEndMs != null && exportEndMs!! <= clamped + 500L) exportEndMs = (clamped + 2000L).coerceAtMost(windowEndMs)
            },
            onDragEndHandleMs = { epochMs ->
                val clamped = epochMs.coerceIn(windowStartMs, windowEndMs)
                exportEndMs = clamped
                if (exportStartMs != null && exportStartMs!! >= clamped - 500L) exportStartMs = (clamped - 2000L).coerceAtLeast(windowStartMs)
            },
            onPinchZoom = { factor ->
                if (factor > 1.08f && zoomIndex < SCRUB_ZOOM_SPANS_MS.lastIndex) { zoomCenterEpochMs = currentEpochMs; zoomIndex++ }
                else if (factor < 0.92f && zoomIndex > 0) { zoomCenterEpochMs = currentEpochMs; zoomIndex-- }
            },
        )

        // 3. Effortless Backwards Tracking Transport Row: -15m | -1m | -10s | [▶/❚❚] | +10s | +1m | Speed
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            UniFiCtrlBtn("-15m", Modifier.weight(1f)) { jumpToEpochMs(currentEpochMs - 900_000L, false) }
            UniFiCtrlBtn("-1m", Modifier.weight(0.9f)) { jumpToEpochMs(currentEpochMs - 60_000L, false) }
            UniFiCtrlBtn("-10s", Modifier.weight(0.95f)) { jumpToEpochMs(currentEpochMs - 10_000L, false) }
            Surface(
                color = AccentCyan,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier.weight(1.15f).height(34.dp).clickable { setAllPlaying(!isPlaying) },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = PrimaryFg,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            UniFiCtrlBtn("+10s", Modifier.weight(0.95f)) { jumpToEpochMs(currentEpochMs + 10_000L, false) }
            UniFiCtrlBtn("+1m", Modifier.weight(0.9f)) { jumpToEpochMs(currentEpochMs + 60_000L, false) }
            val spdTxt = if (speed < 1f) "${speed}x" else "${speed.toInt()}x"
            UniFiCtrlBtn(spdTxt, Modifier.weight(0.85f), textColor = WarnAmber) {
                setAllSpeed(when (speed) { 0.25f -> 0.5f; 0.5f -> 1f; 1f -> 2f; 2f -> 4f; else -> 0.25f })
            }
        }

        // 4. shadcn Start Here / Finish Here / Jump Date-Time Row
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                color = CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, LiveGreen.copy(alpha = 0.45f)),
                modifier = Modifier.weight(1f).clickable {
                    exportStartMs = currentEpochMs
                    if (exportEndMs != null && exportEndMs!! <= currentEpochMs) exportEndMs = (currentEpochMs + 30_000L).coerceAtMost(windowEndMs)
                    onToast("Start: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
            ) {
                Text(
                    text = exportStartMs?.let { "In ${formatPreciseTime(it, zoomIndex >= 4)}" } ?: "Start Here",
                    color = LiveGreen,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp),
                    maxLines = 1,
                )
            }
            Surface(
                color = CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.45f)),
                modifier = Modifier.weight(1f).clickable {
                    exportEndMs = currentEpochMs
                    if (exportStartMs != null && exportStartMs!! >= currentEpochMs) exportStartMs = (currentEpochMs - 30_000L).coerceAtLeast(windowStartMs)
                    onToast("End: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
            ) {
                Text(
                    text = exportEndMs?.let { "Out ${formatPreciseTime(it, zoomIndex >= 4)}" } ?: "Finish Here",
                    color = WarnAmber,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp),
                    maxLines = 1,
                )
            }
            if (exportStartMs != null || exportEndMs != null) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable { exportStartMs = null; exportEndMs = null },
                ) { Text("✕", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)) }
            }
            Surface(
                color = CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.clickable { showDateTimePicker = true },
            ) {
                Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Default.Schedule, contentDescription = "Pick Date/Time", tint = TextBright, modifier = Modifier.size(13.dp))
                    Text("Time", color = TextBright, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // 5. Event Snap + Quick Hour/Camera Switcher Pills
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            item {
                UniFiFilterPill("← 1h", false) {
                    jumpToEpochMs(currentEpochMs - 3_600_000L, false)
                }
            }
            item {
                UniFiFilterPill("1h →", false) {
                    jumpToEpochMs(currentEpochMs + 3_600_000L, false)
                }
            }
            items(windowEvents.take(10), key = { it.id }) { ev ->
                val evStartMs = ((ev.startTime - 2.0) * 1000.0).toLong().coerceIn(windowStartMs, windowEndMs)
                val evEndMs = (((ev.endTime ?: (ev.startTime + 15.0)) + 2.0) * 1000.0).toLong().coerceIn(evStartMs + 2000L, windowEndMs)
                val dur = ((evEndMs - evStartMs) / 1000L).coerceAtLeast(2)
                UniFiFilterPill("${ev.label.replaceFirstChar { it.uppercase() }} ${formatClock(ev.startTime.toLong())} (${dur}s)", exportStartMs == evStartMs && exportEndMs == evEndMs) {
                    exportStartMs = evStartMs; exportEndMs = evEndMs
                    zoomCenterEpochMs = evStartMs
                    jumpToEpochMs(evStartMs, false)
                    onToast("Selected ${ev.label} (${dur}s) — tap Export or drag IN/OUT")
                }
            }
            items(cameras.filter { it.isOutdoor }.ifEmpty { cameras }) { c ->
                UniFiFilterPill(c.label, c.id == target.camera) { onSelectCamera(c.id) }
            }
        }

        // 6. shadcn Primary Talk + Outline Export MP4 + Audio + Share
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    if (talking) {
                        talkSession.stop(); talking = false; onToast("Two-way talk stopped")
                    } else {
                        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (hasPerm) {
                            talking = true
                            talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
                        } else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (talking) AlarmRed else AccentCyan,
                    contentColor = if (talking) Color.White else PrimaryFg,
                ),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(vertical = 9.dp, horizontal = 12.dp),
                modifier = Modifier.weight(1.15f),
            ) {
                Icon(if (talking) Icons.Default.Mic else Icons.Default.MicNone, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (talking) "Talking…" else "Talk", fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp)
            }

            Surface(
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.clickable {
                    val s = (exportStartMs?.div(1000L)) ?: (currentEpochSec - 15)
                    val e = (exportEndMs?.div(1000L)) ?: (s + 60)
                    val dur = (maxOf(s, e) - minOf(s, e)).coerceAtLeast(2)
                    scope.launch {
                        onToast("Exporting ${dur}s MP4 (${if (exportIncludeAudio) "with audio" else "no audio"})…")
                        val r = MediaSaver.saveClipToGallery(context, site, target.camera, s, e, exportIncludeAudio)
                        onToast(if (r.isSuccess) "Saved ${dur}s MP4 to Movies/FrigView" else "Clip export failed")
                    }
                },
            ) {
                Row(modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = TextBright, modifier = Modifier.size(15.dp))
                    Text("Export MP4", color = TextBright, fontWeight = FontWeight.Medium, fontSize = 11.sp)
                }
            }

            Surface(
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.size(36.dp).clickable { vodMuted = !vodMuted },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (vodMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Scrub Audio",
                        tint = if (vodMuted) TextMuted else LiveGreen,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Surface(
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.size(36.dp).clickable {
                    val s = (exportStartMs?.div(1000L)) ?: (currentEpochSec - 15)
                    val e = (exportEndMs?.div(1000L)) ?: (s + 60)
                    scope.launch {
                        onToast("Preparing clip to share…")
                        val r = MediaSaver.shareClip(context, site, target.camera, s, e, exportIncludeAudio)
                        if (r.isFailure) onToast("Share failed")
                    }
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Share, contentDescription = "Share Clip", tint = TextBright, modifier = Modifier.size(15.dp))
                }
            }
        }
    }

    val videoPane: @Composable BoxScope.() -> Unit = {
        when {
            multiCamSync && extraSyncPlayers.isNotEmpty() -> {
                val allSync = listOf(target.camera to vodPlayer) + extraSyncPlayers
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    allSync.chunked(2).forEach { rowItems ->
                        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            rowItems.forEach { (camId, player) ->
                                Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black)) {
                                    AndroidView(
                                        factory = { ctx ->
                                            (LayoutInflater.from(ctx).inflate(R.layout.player_texture_view, null) as PlayerView).apply {
                                                useController = false
                                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                                this.player = player
                                            }
                                        },
                                        update = { if (it.player !== player) it.player = player },
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Text(
                                        text = "SYNC · ${friendlyCameraName(camId)}",
                                        color = Color.White,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.align(Alignment.TopStart).padding(5.dp).clip(RoundedCornerShape(999.dp)).background(UniFiGlass).padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            splitMode -> {
                // DEFAULT: Simultaneous Split (Top = Recorded Scrub, Bottom = Live Feed!)
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(0.54f).background(Color.Black)) {
                        ZoomableBox(modifier = Modifier.fillMaxSize()) {
                            AndroidView(
                                factory = { ctx ->
                                    (LayoutInflater.from(ctx).inflate(R.layout.player_texture_view, null) as PlayerView).apply {
                                        useController = false
                                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        player = vodPlayer
                                    }
                                },
                                update = { if (it.player !== vodPlayer) it.player = vodPlayer },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (vodBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.align(Alignment.Center).size(26.dp),
                                strokeWidth = 2.5.dp,
                                color = AccentCyan,
                            )
                        } else if (segmentsLoaded && segments.isEmpty()) {
                            Text(
                                text = "No recording in this hour — tap Time to jump",
                                color = WarnAmber,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(8.dp)).background(UniFiGlass).padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        } else if (vodError != null) {
                            Text(
                                text = vodError!!,
                                color = WarnAmber,
                                fontSize = 11.sp,
                                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(8.dp)).background(UniFiGlass).padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        // Bottom-left SCRUB date/time pill (clickable to open Date/Time Picker!)
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(UniFiGlass)
                                .border(1.dp, AccentCyan.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                                .clickable { showDateTimePicker = true }
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text("SCRUB", color = UniFiBlueSoft, fontWeight = FontWeight.ExtraBold, fontSize = 9.sp)
                            Text(formatDayClock(currentEpochSec), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 10.5.sp)
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Pick time", tint = UniFiBlueSoft, modifier = Modifier.size(14.dp))
                        }
                    }

                    Spacer(Modifier.height(2.dp))

                    // Simultaneous LIVE Feed (Sub stream for instant <0.3s load!)
                    Box(Modifier.fillMaxWidth().weight(0.46f).background(Color.Black)) {
                        ZoomableBox(modifier = Modifier.fillMaxSize(), onDoubleTap = { onOpenFullScreen(target.camera) }) {
                            LiveCameraPlayer(
                                site = site,
                                streamName = activeCamInfo.subStream,
                                modifier = Modifier.fillMaxSize(),
                                mute = true,
                                fillCrop = false,
                                reconnectEpoch = reconnectEpoch,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(UniFiGlass)
                                .border(1.dp, UniFiHairline, RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(LiveGreen))
                            Text("LIVE · ${activeCamInfo.label}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                        }
                    }
                }
            }
            else -> {
                // Single Big Scrub Viewport
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    ZoomableBox(modifier = Modifier.fillMaxSize()) {
                        AndroidView(
                            factory = { ctx ->
                                (LayoutInflater.from(ctx).inflate(R.layout.player_texture_view, null) as PlayerView).apply {
                                    useController = false
                                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    player = vodPlayer
                                }
                            },
                            update = { if (it.player !== vodPlayer) it.player = vodPlayer },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (vodBuffering) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 2.5.dp, color = AccentCyan)
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(UniFiGlass)
                            .border(1.dp, AccentCyan.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                            .clickable { showDateTimePicker = true }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text("SCRUB", color = UniFiBlueSoft, fontWeight = FontWeight.ExtraBold, fontSize = 9.5.sp)
                        Text(formatDayClock(currentEpochSec), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Pick time", tint = UniFiBlueSoft, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        // Passive top-left camera label only (ZERO clickable buttons at the top!)
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(UniFiGlass)
                .border(1.dp, UniFiHairline, RoundedCornerShape(999.dp))
                .padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(activeCamInfo.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            Text("· ${site.name}", color = TextMuted, fontSize = 10.sp)
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black), content = videoPane)
            Column(
                modifier = Modifier.width(320.dp).fillMaxHeight().background(PanelDark).verticalScroll(rememberScrollState()).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.Bottom),
                content = scrubControls,
            )
        }
    } else {
        Column(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), content = videoPane)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PanelDark)
                    .border(BorderStroke(1.dp, UniFiHairline))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = scrubControls,
            )
        }
    }

    if (showDateTimePicker) {
        DateTimeJumpDialog(
            initialEpochSec = currentEpochSec,
            onDismiss = { showDateTimePicker = false },
            onJump = { pickedEpochSec ->
                showDateTimePicker = false
                val (ns, ne) = computeWindowForEpoch(pickedEpochSec, windowDurationSec)
                windowStart = ns
                windowEnd = ne
                currentEpochMs = pickedEpochSec * 1000L
                zoomIndex = 0
                zoomCenterEpochMs = currentEpochMs
                onToast("Jumped to ${formatDayClock(pickedEpochSec)}")
            },
        )
    }
}

/**
 * Clean UniFi-style Date & Time Jump Dialog:
 * Pick Day (Today / Yesterday / -2d..-6d) + 24-Hour Grid (00..23) + Minute Slider (:00..:59).
 */
@Composable
private fun DateTimeJumpDialog(
    initialEpochSec: Long,
    onDismiss: () -> Unit,
    onJump: (Long) -> Unit,
) {
    val nowCal = remember { Calendar.getInstance() }
    val initCal = remember(initialEpochSec) {
        Calendar.getInstance().apply { timeInMillis = initialEpochSec * 1000L }
    }
    var selectedDaysAgo by remember {
        val diffDays = ((nowCal.timeInMillis - initCal.timeInMillis) / 86_400_000L).toInt().coerceIn(0, 6)
        mutableIntStateOf(diffDays)
    }
    var selectedHour by remember { mutableIntStateOf(initCal.get(Calendar.HOUR_OF_DAY)) }
    var selectedMinute by remember { mutableIntStateOf(initCal.get(Calendar.MINUTE)) }

    val dayFormat = remember { SimpleDateFormat("EEE dd", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        shape = RoundedCornerShape(12.dp),
        title = {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Jump to Date & Time", color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(
                    text = String.format(Locale.US, "%02d:%02d", selectedHour, selectedMinute),
                    color = TextBright,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 1. Day selector
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items((0..6).toList()) { d ->
                        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -d) }
                        val lbl = when (d) {
                            0 -> "Today"
                            1 -> "Yesterday"
                            else -> dayFormat.format(Date(cal.timeInMillis))
                        }
                        val sel = selectedDaysAgo == d
                        Surface(
                            color = if (sel) AccentCyan else CardDark,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, if (sel) AccentCyan else UniFiHairline),
                            modifier = Modifier.clickable { selectedDaysAgo = d },
                        ) {
                            Text(lbl, color = if (sel) PrimaryFg else TextBright, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                        }
                    }
                }

                // 2. 24-Hour Grid (4 rows x 6 columns)
                Text("Hour (24h)", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                val nowHour = nowCal.get(Calendar.HOUR_OF_DAY)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    (0..23).chunked(6).forEach { rowHours ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            rowHours.forEach { h ->
                                val isFuture = selectedDaysAgo == 0 && h > nowHour
                                val sel = selectedHour == h
                                Surface(
                                    color = when {
                                        sel -> AccentCyan
                                        isFuture -> BgDark
                                        else -> CardDark
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    border = BorderStroke(1.dp, if (sel) AccentCyan else UniFiHairline),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(30.dp)
                                        .clickable(enabled = !isFuture) { selectedHour = h },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = String.format(Locale.US, "%02d", h),
                                            color = if (sel) PrimaryFg else if (isFuture) Color(0x44A1A1AA) else TextBright,
                                            fontSize = 11.sp,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Minute Slider + Quick Quarter-Hour pills
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Minute: :${String.format(Locale.US, "%02d", selectedMinute)}", color = TextBright, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(0, 15, 30, 45).forEach { m ->
                            Surface(
                                color = if (selectedMinute == m) AccentCyan else CardDark,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, if (selectedMinute == m) AccentCyan else UniFiHairline),
                                modifier = Modifier.clickable { selectedMinute = m },
                            ) { Text(":${String.format(Locale.US, "%02d", m)}", color = if (selectedMinute == m) PrimaryFg else TextBright, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) }
                        }
                    }
                }
                Slider(
                    value = selectedMinute.toFloat(),
                    onValueChange = { selectedMinute = it.toInt().coerceIn(0, 59) },
                    valueRange = 0f..59f,
                    colors = SliderDefaults.colors(thumbColor = AccentCyan, activeTrackColor = AccentCyan, inactiveTrackColor = ShadcnAccent),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cal = Calendar.getInstance().apply {
                        add(Calendar.DAY_OF_YEAR, -selectedDaysAgo)
                        set(Calendar.HOUR_OF_DAY, selectedHour)
                        set(Calendar.MINUTE, selectedMinute)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    val nowSec = System.currentTimeMillis() / 1000L
                    onJump((cal.timeInMillis / 1000L).coerceAtMost(nowSec - 10L))
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = PrimaryFg),
                shape = RoundedCornerShape(8.dp),
            ) { Text("Jump to Time", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextMuted) } },
    )
}

@Composable
private fun VideoGlassPill(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text = text,
        color = if (active) PrimaryFg else TextBright,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) AccentCyan else CardDark)
            .border(1.dp, if (active) AccentCyan else UniFiHairline, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun UniFiCtrlBtn(text: String, modifier: Modifier = Modifier, textColor: Color = TextBright, onClick: () -> Unit) {
    Surface(
        color = CardDark,
        shape = RoundedCornerShape(7.dp),
        border = BorderStroke(1.dp, UniFiHairline),
        modifier = modifier.height(34.dp).clickable { onClick() },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text = text, color = textColor, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}
