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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class ScrubSubTab(val label: String, val icon: ImageVector) {
    TIMELINE("Timeline", Icons.Default.Timeline),
    MOTION("Motion", Icons.Default.DirectionsRun),
    PEOPLE("People", Icons.Default.Person),
    VEHICLES("Vehicles", Icons.Default.DirectionsCar),
    LPR("Plates", Icons.Default.Badge),
}

private fun computeWindowForEpoch(targetSec: Long, durationSec: Long = 7200L): Pair<Long, Long> {
    val nowSec = System.currentTimeMillis() / 1000L
    val clampedTarget = targetSec.coerceAtMost(nowSec - 5L)
    val endSec = if (nowSec - clampedTarget <= 900L) {
        nowSec
    } else {
        minOf(nowSec, clampedTarget + durationSec / 2L)
    }
    val startSec = (endSec - durationSec).coerceAtLeast(0L)
    return startSec to endSec
}

private val shortDayFmt = SimpleDateFormat("MMM d", Locale.getDefault())
private val clipTimeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
private val lprTimeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

/**
 * Recordings for one camera: video on top, then a scrolling timeline or clip lists, with every control
 * at the bottom where a thumb can reach.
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
    onSelectCamera: (String, Long) -> Unit,
    onOpenFullScreen: (String) -> Unit,
    onToggleAlarms: () -> Unit,
    onToggleFloodlights: () -> Unit,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val windowDurationSec = 7200L // 2-hour smooth sliding window

    val initWindow = remember(target) { computeWindowForEpoch(target.centerEpochSec, windowDurationSec) }
    var windowStart by remember(target) { mutableStateOf(initWindow.first) }
    var windowEnd by remember(target) { mutableStateOf(initWindow.second) }

    var splitMode by remember { mutableStateOf(true) }
    var multiCamSync by remember { mutableStateOf(false) }
    var maximized by remember { mutableStateOf(false) }
    var activeSubTab by remember { mutableStateOf(ScrubSubTab.TIMELINE) }
    var showDateTimePicker by remember { mutableStateOf(false) }
    var vodMuted by remember { mutableStateOf(true) }
    var lprQuery by remember { mutableStateOf("") }

    var segments by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf<List<RecordingSegment>>(emptyList()) }
    var windowEvents by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    var dayEvents by remember(site.id, target.camera) { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    var segmentsLoaded by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf(false) }

    var currentEpochMs by remember(target) {
        mutableStateOf(target.centerEpochSec.coerceIn(initWindow.first, initWindow.second) * 1000L)
    }
    var dragging by remember { mutableStateOf(false) }
    // Frigate didn't say what is recorded, so nothing is known about gaps.
    var loadFailed by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf(false) }
    // Dragged past the footage that is loaded.
    val outside = currentEpochMs / 1000L !in windowStart..windowEnd
    // Parked where nothing was recorded. The player can only sit on a clip, so its position is ignored.
    var inGap by remember(target) { mutableStateOf(false) }
    var lastLiveSeekWallMs by remember { mutableLongStateOf(0L) }
    var vodBuffering by remember { mutableStateOf(true) }
    var vodError by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }
    // Opened so soon that Frigate hasn't saved the video yet.
    var beingSaved by remember(target) { mutableStateOf(false) }

    var zoomIndex by remember { mutableIntStateOf(0) }
    var exportStartMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportEndMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportIncludeAudio by remember { mutableStateOf(true) }
    var showClipTools by remember(target.camera) { mutableStateOf(false) }

    LaunchedEffect(target) {
        val from = target.centerEpochSec
        // Up to and including what set the alert off, which starts a few seconds in.
        val until = from + 8L
        while (System.currentTimeMillis() / 1000L - from < 90L) {
            val saved = FrigateApi.fetchSegments(site, target.camera, from - 10L, until + 10L).any { it.endMs >= until * 1000L }
            if (saved && !beingSaved) break
            if (saved) {
                currentEpochMs = from * 1000L
                vodError = null
                // Loads the timeline and the video again, now that they include it.
                windowEnd = System.currentTimeMillis() / 1000L
                break
            }
            beingSaved = true
            delay(2000)
        }
        beingSaved = false
    }

    // Fetch segments + events for the active 2-hour window
    LaunchedEffect(site.id, target.camera, windowStart, windowEnd) {
        segmentsLoaded = false
        FrigateApi.ensureLogin(site)
        var found = FrigateApi.fetchSegmentsOrNull(site, target.camera, windowStart, windowEnd)
        while (found == null) {
            loadFailed = true
            delay(2000)
            found = FrigateApi.fetchSegmentsOrNull(site, target.camera, windowStart, windowEnd)
        }
        loadFailed = false
        segments = found
        windowEvents = FrigateApi.searchEvents(
            site = site,
            cameras = listOf(target.camera),
            afterSec = windowStart,
            beforeSec = windowEnd,
            limit = 120,
        ).sortedByDescending { it.startTime }
        segmentsLoaded = true
    }

    // Fetch 48-hour events for Motion / People / Vehicles / LPR tabs
    LaunchedEffect(site.id, target.camera) {
        FrigateApi.ensureLogin(site)
        val after48h = System.currentTimeMillis() / 1000L - 172_800L
        dayEvents = FrigateApi.searchEvents(
            site = site,
            cameras = listOf(target.camera),
            afterSec = after48h,
            limit = 120,
        ).sortedByDescending { it.startTime }
    }

    // Loads the footage around the finger once it slows down, without waiting for it to let go.
    LaunchedEffect(outside, currentEpochMs / 60_000L) {
        if (!outside) return@LaunchedEffect
        delay(250)
        val (ns, ne) = computeWindowForEpoch(currentEpochMs / 1000L, windowDurationSec)
        windowStart = ns
        windowEnd = ne
    }

    val initialVodSeekMs = ((currentEpochMs - windowStart * 1000L).coerceIn(0L, (windowEnd - windowStart) * 1000L))
    // Never recreate ExoPlayer when muting/unmuting: toggle trackSelector + volume live in <1ms!
    val vodHandle = remember(site.id, target.camera, windowStart, windowEnd) {
        LivePlayers.recordingOpened()
        buildVodPlayerHandle(context, site, target.camera, windowStart, windowEnd, initialVodSeekMs, muteAudio = vodMuted)
    }
    val vodPlayer = vodHandle.player
    LaunchedEffect(vodHandle, vodMuted) {
        vodHandle.setMuted(vodMuted)
    }

    LaunchedEffect(segmentsLoaded, vodPlayer) {
        if (segmentsLoaded && !outside && !beingSaved) inGap = inRecordingGap(currentEpochMs, segments, System.currentTimeMillis())
        if (inGap) vodPlayer.pause()
        if (segmentsLoaded && segments.isNotEmpty() && !outside) {
            val mapped = epochMsToVodMs(currentEpochMs, windowStart, segments, vodPlayer.duration)
            vodPlayer.seekTo(mapped)
        }
    }

    DisposableEffect(vodPlayer) {
        vodError = null
        vodBuffering = vodPlayer.playbackState != Player.STATE_READY
        var tries = 0
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                vodBuffering = (state == Player.STATE_BUFFERING)
                if (state == Player.STATE_READY) vodError = null
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (LivePlayers.onRecordingFailure(error) && tries++ < 3) {
                    // The decoders just let go of need a moment to become free.
                    vodBuffering = true
                    scope.launch {
                        delay(600L * tries)
                        vodPlayer.prepare()
                    }
                    return
                }
                vodBuffering = false
                val missing = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode == 404
                vodError = if (missing) "No recording for this time" else "Couldn't play this recording. Close it and try again."
            }
        }
        vodPlayer.addListener(listener)
        onDispose {
            vodPlayer.removeListener(listener)
            vodPlayer.release()
            LivePlayers.recordingClosed()
        }
    }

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
    // Each camera has its own gaps, so each needs its own recordings to land on the same moment.
    var syncSegments by remember(site.id, syncCameras, windowStart, windowEnd) { mutableStateOf<Map<String, List<RecordingSegment>>>(emptyMap()) }
    LaunchedEffect(extraSyncPlayers) {
        for ((camId, player) in extraSyncPlayers) {
            val segs = FrigateApi.fetchSegments(site, camId, windowStart, windowEnd)
            syncSegments = syncSegments + (camId to segs)
            player.seekTo(epochMsToVodMs(currentEpochMs, windowStart, segs, player.duration))
        }
    }
    DisposableEffect(extraSyncPlayers) { onDispose { extraSyncPlayers.forEach { it.second.release() } } }

    var talking by remember(target.camera) { mutableStateOf(false) }
    val talkSession = remember(site.id, target.camera) { TwoWayTalkSession() }
    val activeCamInfo = cameras.firstOrNull { it.id == target.camera }
        ?: CameraInfo(target.camera, friendlyCameraName(target.camera), "${target.camera}_sub", "${target.camera}_main", true)

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            talking = true
            talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
        } else onToast("Allow the microphone to talk through a camera")
    }
    DisposableEffect(talkSession) { onDispose { talkSession.stop() } }

    LaunchedEffect(vodPlayer, segments) {
        while (true) {
            if (!dragging && !inGap && !beingSaved && segmentsLoaded && vodPlayer.playbackState == Player.STATE_READY) {
                val pos = vodPlayer.currentPosition.coerceAtLeast(0L)
                currentEpochMs = vodMsToEpochMs(pos, windowStart, segments, vodPlayer.duration)
                isPlaying = vodPlayer.isPlaying
            }
            delay(200)
        }
    }

    fun jumpToEpochMs(epochMs: Long, isDrag: Boolean) {
        val nowMs = System.currentTimeMillis()
        val clampedEpochMs = epochMs.coerceAtMost(nowMs - 3000L).coerceAtLeast(0L)
        currentEpochMs = clampedEpochMs
        val epochSec = clampedEpochMs / 1000L

        if (!isDrag && (epochSec < windowStart + 5L || epochSec > windowEnd - 5L)) {
            val (ns, ne) = computeWindowForEpoch(epochSec, windowDurationSec)
            windowStart = ns
            windowEnd = ne
            return
        }

        if (epochSec !in windowStart..windowEnd) {
            inGap = false
            return
        }

        val wasInGap = inGap
        inGap = segmentsLoaded && inRecordingGap(clampedEpochMs, segments, nowMs)
        if (inGap) {
            (listOf(vodPlayer) + extraSyncPlayers.map { it.second }).forEach { it.pause() }
            return
        }
        if (wasInGap && isPlaying) (listOf(vodPlayer) + extraSyncPlayers.map { it.second }).forEach { it.play() }

        val nowWall = System.currentTimeMillis()
        if (isDrag && nowWall - lastLiveSeekWallMs < 180L) return
        lastLiveSeekWallMs = nowWall

        val vodMs = epochMsToVodMs(clampedEpochMs, windowStart, segments, vodPlayer.duration)
        vodPlayer.setSeekParameters(if (isDrag) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
        vodPlayer.seekTo(vodMs)
        extraSyncPlayers.forEach {
            it.second.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            it.second.seekTo(epochMsToVodMs(clampedEpochMs, windowStart, syncSegments[it.first].orEmpty(), it.second.duration))
        }
    }

    fun step(deltaMs: Long) = jumpToEpochMs(stepOverGap(currentEpochMs, currentEpochMs + deltaMs, segments), false)

    fun selectAndJumpToEvent(ev: FrigateEvent) {
        val sMs = ((ev.startTime - 2.0) * 1000.0).toLong().coerceAtLeast(0L)
        val eMs = (((ev.endTime ?: (ev.startTime + 15.0)) + 2.0) * 1000.0).toLong().coerceAtLeast(sMs + 2000L)
        exportStartMs = sMs
        exportEndMs = eMs
        jumpToEpochMs(sMs, false)
        val dur = ((eMs - sMs) / 1000L).coerceAtLeast(2)
        onToast("${dur} s clip picked. Tap Save clip to keep it.")
    }

    fun setAllPlaying(play: Boolean) {
        if (play && inGap) {
            val next = segments.firstOrNull { it.startMs >= currentEpochMs }
            if (next == null) {
                onToast("No recording after this for now. Scroll on to look further.")
                return
            }
            isPlaying = true
            jumpToEpochMs(next.startMs, false)
            return
        }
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
    val zoomLabel = VERTICAL_ZOOM_SPANS_MS[zoomIndex].second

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

    // Video Viewport (Split Scrub+Live TOP/BOTTOM by default, or Single Scrub, or Sync 4x)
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
                                    PictureTag(friendlyCameraName(camId), Modifier.align(Alignment.TopStart).padding(6.dp))
                                    val none = if (camId == target.camera) segmentsLoaded && segments.isEmpty() else syncSegments[camId]?.isEmpty() == true
                                    if (none) Text("No recording", color = TextMuted, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                val clip: @Composable (Modifier) -> Unit = { m ->
                    Box(m.background(Color.Black)) {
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
                        if (beingSaved || loadFailed || outside || inGap || vodError != null || (segmentsLoaded && segments.isEmpty())) {
                            // Covers the last picture, which belongs to another time.
                            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                                Text(
                                    when {
                                        loadFailed -> "Can't reach Frigate. Trying again."
                                        outside -> "Loading"
                                        beingSaved -> "Still being saved. It plays in a moment."
                                        inGap -> "No recording for this time"
                                        else -> vodError ?: "No recording for this time"
                                    },
                                    color = TextBright,
                                    fontSize = 13.sp,
                                )
                            }
                        } else if (vodBuffering) {
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center).size(24.dp), strokeWidth = 2.dp, color = AccentCyan)
                        }
                        if (splitMode) PictureTag("Recorded", Modifier.align(Alignment.BottomStart).padding(6.dp))
                    }
                }
                val live: @Composable (Modifier) -> Unit = { m ->
                    Box(m.background(Color.Black)) {
                        ZoomableBox(modifier = Modifier.fillMaxSize(), onDoubleTap = { onOpenFullScreen(target.camera) }) {
                            LiveCameraPlayer(
                                site = site,
                                streamName = activeCamInfo.subStream,
                                modifier = Modifier.fillMaxSize(),
                                mute = true,
                                fillCrop = false,
                                reconnectEpoch = reconnectEpoch,
                                snapshotCameraId = target.camera,
                            )
                        }
                        PictureTag("Live", Modifier.align(Alignment.BottomEnd).padding(6.dp), dot = LiveGreen)
                    }
                }
                // Only the live half comes and goes, so switching never reloads the clip.
                if (maximized && !isLandscape) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        clip(Modifier.weight(1f).fillMaxWidth())
                        if (splitMode) live(Modifier.weight(1f).fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        clip(Modifier.weight(1f).fillMaxHeight())
                        if (splitMode) live(Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }

        if (!multiCamSync) {
            var camMenuOpen by remember { mutableStateOf(false) }
            Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(UniFiGlass)
                        .clickable(enabled = cameras.size > 1) { camMenuOpen = true }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(activeCamInfo.label, color = TextBright, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    if (cameras.size > 1) {
                        Icon(Icons.Default.ArrowDropDown, contentDescription = "Switch camera", tint = TextMuted, modifier = Modifier.size(16.dp))
                    }
                }
                DropdownMenu(
                    expanded = camMenuOpen,
                    onDismissRequest = { camMenuOpen = false },
                    containerColor = PanelDark,
                ) {
                    cameras.forEach { cam ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = cam.label,
                                    color = if (cam.id == target.camera) LiveGreen else TextBright,
                                    fontSize = 14.sp,
                                    fontWeight = if (cam.id == target.camera) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            onClick = {
                                camMenuOpen = false
                                if (cam.id != target.camera) onSelectCamera(cam.id, currentEpochSec)
                            },
                        )
                    }
                }
            }
            PictureTag(formatDayClock(currentEpochSec), Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
    }

    // Middle Scrollable Content: UniFi Vertical Timeline OR Verkada 2-Col Clip Grid OR Verkada LPR Table
    val middleContent: @Composable BoxScope.() -> Unit = {
        when (activeSubTab) {
            ScrubSubTab.TIMELINE -> {
                VerticalScrubTimeline(
                    site = site,
                    currentEpochMs = currentEpochMs,
                    zoomIndex = zoomIndex,
                    segments = segments,
                    events = (windowEvents + dayEvents).distinctBy { it.id },
                    selectionStartMs = exportStartMs,
                    selectionEndMs = exportEndMs,
                    onScrubToMs = { epochMs, isDrag ->
                        dragging = isDrag
                        jumpToEpochMs(epochMs, isDrag)
                    },
                    onSelectEvent = { ev -> selectAndJumpToEvent(ev) },
                    onPinchZoom = { factor ->
                        if (factor > 1.08f && zoomIndex < VERTICAL_ZOOM_SPANS_MS.lastIndex) zoomIndex++
                        else if (factor < 0.92f && zoomIndex > 0) zoomIndex--
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                ShButton(
                    shortDayFmt.format(Date(currentEpochMs)),
                    { showDateTimePicker = true },
                    Modifier.align(Alignment.BottomStart).padding(10.dp).background(BgDark, RoundedCornerShape(8.dp)),
                    icon = Icons.Default.CalendarMonth,
                )
                ShButton(
                    "Now",
                    {
                        jumpToEpochMs(System.currentTimeMillis() - 8000L, false)
                        setAllPlaying(true)
                    },
                    Modifier.align(Alignment.BottomEnd).padding(10.dp),
                    ShVariant.Primary,
                )
            }

            ScrubSubTab.MOTION, ScrubSubTab.PEOPLE, ScrubSubTab.VEHICLES -> {
                val filteredClips = remember(dayEvents, activeSubTab) {
                    when (activeSubTab) {
                        ScrubSubTab.PEOPLE -> dayEvents.filter { it.label == "person" }
                        ScrubSubTab.VEHICLES -> dayEvents.filter { it.label in setOf("car", "truck", "motorcycle", "bus") || it.plate != null }
                        else -> dayEvents
                    }
                }
                if (filteredClips.isEmpty()) {
                    Box(Modifier.fillMaxSize().background(BgDark), contentAlignment = Alignment.Center) {
                        Text("Nothing here in the last two days", color = TextMuted, fontSize = 14.sp)
                    }
                } else {
                    // Verkada 2-Column Visual Clip Thumbnail Grid (Images 4 & 7)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize().background(BgDark),
                    ) {
                        items(filteredClips, key = { it.id }) { ev ->
                            val dur = ((ev.endTime ?: (ev.startTime + 15.0)) - ev.startTime).toLong().coerceAtLeast(3L)
                            val evStartMs = ((ev.startTime - 2.0) * 1000.0).toLong()
                            val selected = exportStartMs == evStartMs
                            ThumbCard(
                                model = FrigateApi.thumbnailUrl(site, ev.id),
                                title = "${ev.plate ?: ev.subLabel ?: friendlyLabel(ev.label)}, $dur s",
                                time = clipTimeFmt.format(Date((ev.startTime * 1000.0).toLong())),
                                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f),
                                borderColor = if (selected) AccentCyan else UniFiHairline,
                                onClick = { selectAndJumpToEvent(ev) },
                            )
                        }
                    }
                }
            }

            ScrubSubTab.LPR -> {
                // Verkada Dedicated LPR License Plate Recognition Feed (Image 5)
                val plates = remember(dayEvents, lprQuery) {
                    val withPlates = dayEvents.filter { !it.plate.isNullOrBlank() || it.label == "license_plate" }
                    val q = lprQuery.trim().lowercase()
                    if (q.isBlank()) withPlates else withPlates.filter {
                        (it.plate?.lowercase()?.contains(q) == true) ||
                            (it.subLabel?.lowercase()?.contains(q) == true)
                    }
                }
                Column(Modifier.fillMaxSize().background(BgDark)) {
                    if (plates.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text("No plates read in the last two days", color = TextMuted, fontSize = 14.sp)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(plates, key = { it.id }) { ev ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(PanelDark)
                                        .border(1.dp, UniFiHairline, RoundedCornerShape(8.dp))
                                        .clickable { selectAndJumpToEvent(ev) }
                                        .padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AsyncImage(
                                        model = FrigateApi.thumbnailUrl(site, ev.id),
                                        contentDescription = ev.plate ?: "Vehicle",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(72.dp, 46.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(CardDark),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = ev.plate ?: ev.subLabel ?: "Unreadable",
                                            color = TextBright,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                        )
                                        if (!ev.subLabel.isNullOrBlank() && ev.subLabel != ev.plate) {
                                            Text(ev.subLabel, color = TextMuted, fontSize = 13.sp)
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = lprTimeFmt.format(Date((ev.startTime * 1000.0).toLong())),
                                            color = TextBright,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            text = formatAgo(ev.startTime.toLong()),
                                            color = TextMuted,
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    ShField(null, lprQuery, { lprQuery = it }, Modifier.padding(10.dp), placeholder = "Search plates", leadingIcon = Icons.Default.Search)
                }
            }
        }
    }

    fun clipRange(): Pair<Long, Long> {
        val s = exportStartMs?.div(1000L) ?: (currentEpochSec - 15)
        return s to (exportEndMs?.div(1000L) ?: (s + 60))
    }

    val tabs: @Composable () -> Unit = {
        ShTabs(ScrubSubTab.entries.map { it.label }, activeSubTab.ordinal, Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
            activeSubTab = ScrubSubTab.entries[it]
        }
    }

    val clipBarVisible = showClipTools || exportStartMs != null || exportEndMs != null
    val bottomDeck: @Composable ColumnScope.() -> Unit = {
        if (clipBarVisible) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                item {
                    UniFiFilterPill(exportStartMs?.let { "Start ${formatPreciseTime(it, false)}" } ?: "Start here", exportStartMs != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        exportStartMs = currentEpochMs
                        if (exportEndMs != null && exportEndMs!! <= currentEpochMs) exportEndMs = currentEpochMs + 30_000L
                    }
                }
                item {
                    UniFiFilterPill(exportEndMs?.let { "End ${formatPreciseTime(it, false)}" } ?: "End here", exportEndMs != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        exportEndMs = currentEpochMs
                        if (exportStartMs != null && exportStartMs!! >= currentEpochMs) exportStartMs = (currentEpochMs - 30_000L).coerceAtLeast(0L)
                    }
                }
                item { UniFiFilterPill("‹", false) { setAllPlaying(false); step(-100L) } }
                item { UniFiFilterPill("›", false) { setAllPlaying(false); step(100L) } }
                item { UniFiFilterPill(if (exportIncludeAudio) "Audio ON" else "Silent", false) { exportIncludeAudio = !exportIncludeAudio } }
                item {
                    UniFiFilterPill("Save", true) {
                        val (s, e) = clipRange()
                        scope.launch {
                            onToast("Saving clip")
                            val r = MediaSaver.saveClipToGallery(context, site, target.camera, s, e, exportIncludeAudio)
                            onToast(if (r.isSuccess) "Saved to Movies/FrigView" else "Couldn't get that clip from Frigate")
                        }
                    }
                }
                item {
                    UniFiFilterPill("Share", false) {
                        val (s, e) = clipRange()
                        scope.launch {
                            onToast("Getting the clip ready")
                            if (MediaSaver.shareClip(context, site, target.camera, s, e, exportIncludeAudio).isFailure) onToast("Couldn't get that clip from Frigate")
                        }
                    }
                }
                item {
                    UniFiFilterPill("✕", false) {
                        exportStartMs = null
                        exportEndMs = null
                        showClipTools = false
                    }
                }
            }
        }

        // Row 1: Core Playback & Scrub
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            ShIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClose)
            UniFiCtrlBtn("-1m", Modifier.weight(0.9f)) { step(-60_000L) }
            UniFiCtrlBtn("-10s", Modifier.weight(0.9f)) { step(-10_000L) }
            ShButton(
                if (isPlaying && !inGap) "Pause" else "Play",
                { setAllPlaying(!isPlaying || inGap) },
                Modifier.weight(1.35f),
                ShVariant.Primary,
                if (isPlaying && !inGap) Icons.Default.Pause else Icons.Default.PlayArrow,
            )
            UniFiCtrlBtn("+10s", Modifier.weight(0.9f)) { step(10_000L) }
            UniFiCtrlBtn("+1m", Modifier.weight(0.9f)) { step(60_000L) }
            UniFiCtrlBtn(if (speed < 1f) "${speed}x" else "${speed.toInt()}x", Modifier.weight(0.85f)) {
                setAllSpeed(when (speed) { 0.25f -> 0.5f; 0.5f -> 1f; 1f -> 2f; 2f -> 4f; else -> 0.25f })
            }
        }

        // Row 2: Compact Tools Strip (Trim/Save, Talk, Split/Live, Zoom, Sound, 4-Cam, Expand, Full, PiP)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            item {
                UniFiFilterPill(if (clipBarVisible) "Clip ▾" else "Clip", clipBarVisible) {
                    if (clipBarVisible && exportStartMs == null && exportEndMs == null) showClipTools = false
                    else showClipTools = !showClipTools
                }
            }
            item {
                UniFiFilterPill(
                    text = if (talking) "Stop talk" else "Talk",
                    selected = talking,
                    badgeRed = talking,
                ) {
                    if (talking) {
                        talkSession.stop()
                        talking = false
                    } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        talking = true
                        talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
                    } else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            item {
                UniFiFilterPill(if (splitMode && !multiCamSync) "Split" else "Clip only", splitMode && !multiCamSync) {
                    splitMode = !splitMode
                    multiCamSync = false
                }
            }
            item { UniFiFilterPill("Zoom $zoomLabel", false) { zoomIndex = (zoomIndex + 1) % VERTICAL_ZOOM_SPANS_MS.size } }
            item { UniFiFilterPill(if (vodMuted) "Muted" else "Sound", !vodMuted) { vodMuted = !vodMuted } }
            item { UniFiFilterPill("4-Cam", multiCamSync) { multiCamSync = !multiCamSync } }
            item { UniFiFilterPill(if (maximized) "Smaller" else "Bigger", maximized) { maximized = !maximized; activeSubTab = ScrubSubTab.TIMELINE } }
            item { UniFiFilterPill("Full", false) { onOpenFullScreen(target.camera) } }
            item { UniFiFilterPill("PiP", false) { onEnterPip() } }
        }
    }

    // What stays under a maximized picture: a strip of timeline and the main buttons.
    val smallDeck: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().background(PanelDark).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            ShIconButton(Icons.Default.FullscreenExit, "Make smaller", { maximized = false })
            UniFiCtrlBtn("-1m", Modifier.weight(1f)) { step(-60_000L) }
            UniFiCtrlBtn("-10s", Modifier.weight(1f)) { step(-10_000L) }
            UniFiCtrlBtn(if (isPlaying && !inGap) "Pause" else "Play", Modifier.weight(1.3f)) { setAllPlaying(!isPlaying || inGap) }
            UniFiCtrlBtn("+10s", Modifier.weight(1f)) { step(10_000L) }
            UniFiCtrlBtn("+1m", Modifier.weight(1f)) { step(60_000L) }
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            Box(Modifier.weight(if (maximized) 2.4f else 1.1f).fillMaxHeight().background(Color.Black), content = videoPane)
            Column(
                modifier = Modifier.weight(0.9f).fillMaxHeight().background(PanelDark),
            ) {
                if (!maximized) tabs()
                Box(Modifier.fillMaxWidth().weight(1f), content = middleContent)
                if (!maximized) Column(
                    modifier = Modifier.fillMaxWidth().background(PanelDark).border(BorderStroke(1.dp, UniFiHairline)).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    content = bottomDeck,
                ) else smallDeck()
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            // Top Video Player — compact so the vertical scrub timeline gets massive room!
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (maximized) Modifier.weight(1f) else Modifier.height(196.dp))
                    .background(Color.Black),
                content = videoPane,
            )
            if (!maximized) tabs() else Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (maximized) Modifier.height(160.dp) else Modifier.weight(1f)),
                content = middleContent,
            )
            // Bottom-Docked shadcn Thumb Control Deck (2 clean rows + on-demand Clip Trim bar)
            if (maximized) smallDeck() else Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PanelDark)
                    .border(BorderStroke(1.dp, UniFiHairline))
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = bottomDeck,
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
                            },
        )
    }
}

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
                Text("Go to a time", color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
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

                Text("Hour", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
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

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Minute", color = TextBright, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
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
            ) { Text("Go", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextMuted) } },
    )
}

/** Small step button for the playback row. */
@Composable
private fun UniFiCtrlBtn(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = CardDark,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.height(38.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
