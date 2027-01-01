package io.frigview.app

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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

    var videoFocus by remember(target.camera) { mutableStateOf(ScrubVideoFocus.SPLIT) }
    var multiCamSync by remember { mutableStateOf(false) }
    var activeSubTab by remember { mutableStateOf(ScrubSubTab.TIMELINE) }
    var showDateTimePicker by remember { mutableStateOf(false) }
    var vodMuted by remember { mutableStateOf(true) }
    var lprQuery by remember { mutableStateOf("") }

    var segments by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf<List<RecordingSegment>>(emptyList()) }
    var timelineSegments by remember(site.id, target.camera) { mutableStateOf<List<RecordingSegment>>(emptyList()) }
    var windowEvents by remember(site.id, target.camera, windowStart, windowEnd) { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    var dayEvents by remember(site.id, target.camera) { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    // Why the lists for the day may be missing something. Null once they are complete.
    var dayGap by remember(site.id, target.camera) { mutableStateOf<String?>("Loading") }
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
    // Let go of the timeline here. If nothing was recorded, the nearest clip is what they are after.
    var letGoAtMs by remember(target) { mutableStateOf<Long?>(null) }
    var lastLiveSeekWallMs by remember { mutableLongStateOf(0L) }
    var ignorePlayerPosUntilWallMs by remember { mutableLongStateOf(0L) }
    var vodBuffering by remember { mutableStateOf(true) }
    var vodError by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }
    // Opened so soon that Frigate hasn't saved the video yet.
    var beingSaved by remember(target) { mutableStateOf(false) }

    var zoomIndex by remember { mutableIntStateOf(DEFAULT_SCRUB_ZOOM_INDEX) }
    var exportStartMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportEndMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportIncludeAudio by remember { mutableStateOf(true) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(target) {
        val from = target.centerEpochSec
        if (System.currentTimeMillis() / 1000L - from >= 90L) return@LaunchedEffect
        // Up to and including what set the alert off, which starts a few seconds in.
        val until = from + 8L
        while (true) {
            if (kotlin.math.abs(currentEpochMs / 1000L - from) > 15L) break
            val saved = FrigateApi.fetchSegments(site, target.camera, from - 10L, until + 10L).any { it.endMs >= until * 1000L }
            if (saved && !beingSaved) break
            if (saved) {
                currentEpochMs = from * 1000L
                vodError = null
                // Loads the timeline and the video again, now that they include it.
                windowEnd = System.currentTimeMillis() / 1000L
                break
            }
            if (System.currentTimeMillis() / 1000L - from >= 90L) break
            beingSaved = true
            lifecycle.delayInFront(2000)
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
            lifecycle.delayInFront(2000)
            found = FrigateApi.fetchSegmentsOrNull(site, target.camera, windowStart, windowEnd)
        }
        loadFailed = false
        segments = found
        segmentsLoaded = true
        windowEvents = FrigateApi.searchEvents(
            site = site,
            cameras = listOf(target.camera),
            afterSec = windowStart,
            beforeSec = windowEnd,
            limit = 120,
        ).sortedByDescending { it.startTime }
    }

    // Fetch 48-hour events for full-day timeline + Motion / People / Vehicles / LPR tabs
    val anchorDayBucket = (currentEpochMs / 1000L) / 21_600L // refreshes if user jumps >6h into another day
    LaunchedEffect(site.id, target.camera, anchorDayBucket) {
        FrigateApi.ensureLogin(site)
        val nowSec = System.currentTimeMillis() / 1000L
        val anchorSec = (currentEpochMs / 1000L).coerceAtMost(nowSec)
        val afterSec = (anchorSec - 108_000L).coerceAtLeast(0L) // 30h behind anchor
        val beforeSec = minOf(nowSec, anchorSec + 43_200L)       // up to 12h ahead of anchor (clamped to now)
        val day = searchBack("", beforeSec, enough = Int.MAX_VALUE) { before, limit ->
            FrigateApi.searchEventsOrNull(site, listOf(target.camera), afterSec = afterSec, beforeSec = before, limit = limit)
        }
        dayEvents = day?.found.orEmpty().sortedByDescending { it.startTime }
        dayGap = if (day == null) "Can't reach ${site.name}" else day.lookedBackTo?.let { "Nothing found since ${formatDayClock(it)}" }
        // Load full-day recording segments for the wide timeline spine without inflating the 2h HLS VOD playlist.
        val wideSegs = FrigateApi.fetchSegmentsOrNull(site, target.camera, afterSec, beforeSec)
        if (wideSegs != null) timelineSegments = wideSegs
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
        buildVodPlayerHandle(context, site, target.camera, windowStart, windowEnd, initialVodSeekMs, muteAudio = vodMuted, playing = isPlaying, speed = speed)
    }
    val vodPlayer = vodHandle.player
    LaunchedEffect(vodHandle, vodMuted) {
        vodHandle.setMuted(vodMuted)
    }

    LaunchedEffect(segmentsLoaded, vodPlayer) {
        if (segmentsLoaded && !outside && !beingSaved) inGap = inRecordingGap(currentEpochMs, segments, System.currentTimeMillis())
        if (inGap) vodPlayer.pause()
        if (segmentsLoaded && segments.isNotEmpty() && !outside && !inGap) {
            ignorePlayerPosUntilWallMs = System.currentTimeMillis() + 900L
            val mapped = epochMsToVodMs(currentEpochMs, windowStart, segments, vodPlayer.duration)
            vodPlayer.seekTo(mapped)
            if (isPlaying) vodPlayer.play()
        }
    }

    DisposableEffect(vodPlayer) {
        vodError = null
        vodBuffering = vodPlayer.playbackState != Player.STATE_READY
        var tries = 0
        var alignedOnReady = false
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                vodBuffering = (state == Player.STATE_BUFFERING)
                if (state == Player.STATE_READY) {
                    vodError = null
                    if (!alignedOnReady && segmentsLoaded && segments.isNotEmpty() && !outside && !inGap && !dragging) {
                        alignedOnReady = true
                        val actualEpoch = vodMsToEpochMs(vodPlayer.currentPosition.coerceAtLeast(0L), windowStart, segments, vodPlayer.duration)
                        if (kotlin.math.abs(actualEpoch - currentEpochMs) > 2500L) {
                            ignorePlayerPosUntilWallMs = System.currentTimeMillis() + 800L
                            vodPlayer.seekTo(epochMsToVodMs(currentEpochMs, windowStart, segments, vodPlayer.duration))
                        }
                    }
                }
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
            camId to buildVodPlayer(context, site, camId, windowStart, windowEnd, initialVodSeekMs, muteAudio = true, playing = isPlaying && !inGap, speed = speed)
        }
    }
    // Each camera has its own gaps, so each needs its own recordings to land on the same moment.
    var syncSegments by remember(site.id, syncCameras, windowStart, windowEnd) { mutableStateOf<Map<String, List<RecordingSegment>>>(emptyMap()) }
    LaunchedEffect(extraSyncPlayers) {
        for ((camId, player) in extraSyncPlayers) launch {
            var segs = FrigateApi.fetchSegmentsOrNull(site, camId, windowStart, windowEnd)
            while (segs == null) {
                lifecycle.delayInFront(2000)
                segs = FrigateApi.fetchSegmentsOrNull(site, camId, windowStart, windowEnd)
            }
            syncSegments = syncSegments + (camId to segs)
            player.seekTo(epochMsToVodMs(currentEpochMs, windowStart, segs, player.duration))
        }
    }
    DisposableEffect(extraSyncPlayers) { onDispose { extraSyncPlayers.forEach { it.second.release() } } }

    // A player skips over its own gaps, so without this the cameras end up showing different moments.
    LaunchedEffect(extraSyncPlayers, vodPlayer, target) {
        while (extraSyncPlayers.isNotEmpty()) {
            delay(if (inGap) 500 else 2000)
            if (dragging || beingSaved || outside) continue
            // While the chosen camera has nothing to show, it has no position to follow. The others wait at the same moment.
            if (!inGap && vodPlayer.playbackState != Player.STATE_READY) continue
            for ((camId, player) in extraSyncPlayers) {
                val segs = syncSegments[camId]
                if (segs == null) {
                    if (inGap) player.pause()
                    continue
                }
                if (inRecordingGap(currentEpochMs, segs, System.currentTimeMillis())) {
                    player.pause()
                    continue
                }
                if (player.playbackState != Player.STATE_READY && player.playbackState != Player.STATE_ENDED) continue
                val at = vodMsToEpochMs(player.currentPosition.coerceAtLeast(0L), windowStart, segs, player.duration)
                if (outOfStep(currentEpochMs, at, speed)) {
                    player.setSeekParameters(SeekParameters.EXACT)
                    player.seekTo(epochMsToVodMs(currentEpochMs, windowStart, segs, player.duration))
                }
                player.playWhenReady = isPlaying && !inGap
            }
        }
    }

    // Recordings can't be seen from the background or behind floating live video. Stopping lets go of
    // the decoders and keeps the place, the speed and whether it was playing.
    val recordings by rememberUpdatedState(listOf(vodPlayer) + extraSyncPlayers.map { it.second })
    val floating by rememberUpdatedState(isInPipMode)
    fun wakeRecordings() = recordings.filter { it.playbackState == Player.STATE_IDLE }.forEach { it.prepare() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) recordings.forEach { it.stop() }
            if (event == Lifecycle.Event.ON_START && !floating) wakeRecordings()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(isInPipMode) {
        if (isInPipMode) recordings.forEach { it.stop() }
        else if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) wakeRecordings()
    }

    var talking by remember(target.camera) { mutableStateOf(false) }
    val talkSession = rememberTalkSession(site.id, target.camera) { talking = false }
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

    LaunchedEffect(vodPlayer, segments) {
        while (true) {
            val nowWall = System.currentTimeMillis()
            if (!dragging && nowWall >= ignorePlayerPosUntilWallMs && !inGap && !beingSaved && segmentsLoaded && vodPlayer.playbackState == Player.STATE_READY) {
                val pos = vodPlayer.currentPosition.coerceAtLeast(0L)
                currentEpochMs = vodMsToEpochMs(pos, windowStart, segments, vodPlayer.duration)
                isPlaying = vodPlayer.isPlaying
            }
            delay(200)
        }
    }

    fun moveOthersTo(epochMs: Long, isDrag: Boolean) = extraSyncPlayers.forEach { (camId, player) ->
        player.setSeekParameters(if (isDrag) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
        player.seekTo(epochMsToVodMs(epochMs, windowStart, syncSegments[camId].orEmpty(), player.duration))
    }

    fun jumpToEpochMs(epochMs: Long, isDrag: Boolean) {
        val nowMs = System.currentTimeMillis()
        val clampedEpochMs = epochMs.coerceAtMost(nowMs - 3000L).coerceAtLeast(0L)
        beingSaved = false
        letGoAtMs = null
        currentEpochMs = clampedEpochMs
        ignorePlayerPosUntilWallMs = nowMs + if (isDrag) 600L else 1000L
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
            if (!isDrag || nowMs - lastLiveSeekWallMs >= 120L) {
                lastLiveSeekWallMs = nowMs
                moveOthersTo(clampedEpochMs, isDrag)
            }
            return
        }
        if (wasInGap && isPlaying) (listOf(vodPlayer) + extraSyncPlayers.map { it.second }).forEach { it.play() }

        val nowWall = System.currentTimeMillis()
        if (isDrag && nowWall - lastLiveSeekWallMs < 120L) return
        lastLiveSeekWallMs = nowWall

        val vodMs = epochMsToVodMs(clampedEpochMs, windowStart, segments, vodPlayer.duration)
        vodPlayer.setSeekParameters(if (isDrag) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
        vodPlayer.seekTo(vodMs)
        moveOthersTo(clampedEpochMs, isDrag)
    }

    // Waits for the list of recordings, which has to be fetched first after going further back.
    LaunchedEffect(letGoAtMs, segmentsLoaded) {
        val from = letGoAtMs ?: return@LaunchedEffect
        if (!segmentsLoaded) return@LaunchedEffect
        letGoAtMs = null
        // Side by side, the other cameras may well have something at this very moment.
        if (multiCamSync) return@LaunchedEffect
        // Frigate may not have written the last two minutes down yet.
        if (System.currentTimeMillis() - from <= 120_000L) return@LaunchedEffect
        val reach = maxOf(scrubZoomLevel(zoomIndex).spanMs, 3_600_000L)
        val clip = listOfNotNull(nearestClip(from, segments, reach), nearestClip(from, timelineSegments, reach))
            .minByOrNull { kotlin.math.abs(it - from) } ?: return@LaunchedEffect
        if (clip == from) return@LaunchedEffect
        jumpToEpochMs(clip, false)
        if (kotlin.math.abs(clip - from) >= 60_000L) {
            onToast("Nothing recorded at ${formatPreciseTime(from, false)}. Went to the nearest clip.")
        }
    }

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
    val zoom = scrubZoomLevel(zoomIndex)
    val zoomLabel = zoom.label
    val canZoomOut = zoomIndex > 0
    val canZoomIn = zoomIndex < SCRUB_ZOOM_LEVELS.lastIndex
    val displaySegments = if (timelineSegments.isNotEmpty()) timelineSegments else segments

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

    val isFocused = videoFocus != ScrubVideoFocus.SPLIT && !multiCamSync
    BackHandler(enabled = isFocused) {
        videoFocus = ScrubVideoFocus.SPLIT
    }

    // Video Viewport (Split Recorded+Live by default, double-tap either to maximize, or Sync 4x)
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
                                    val segs = if (camId == target.camera) segments.takeIf { segmentsLoaded } else syncSegments[camId]
                                    val none = segs != null && (segs.isEmpty() || inRecordingGap(currentEpochMs, segs, System.currentTimeMillis()))
                                    // Covers the last picture, which belongs to another time.
                                    if (none) Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                                        Text("No recording", color = TextMuted, fontSize = 13.sp)
                                    }
                                    PictureTag(friendlyCameraName(camId), Modifier.align(Alignment.TopStart).padding(6.dp))
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                val clip: @Composable (Modifier) -> Unit = { m ->
                    Box(m.background(Color.Black)) {
                        ZoomableBox(
                            modifier = Modifier.fillMaxSize(),
                            onDoubleTap = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val next = toggleScrubVideoFocus(videoFocus, ScrubVideoFocus.RECORDED)
                                videoFocus = next
                                if (next == ScrubVideoFocus.RECORDED) activeSubTab = ScrubSubTab.TIMELINE
                            },
                        ) {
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
                        PictureTag(
                            if (videoFocus == ScrubVideoFocus.RECORDED) "Recorded · 2× tap to split" else "Recorded",
                            Modifier.align(Alignment.BottomStart).padding(6.dp),
                        )
                    }
                }
                val live: @Composable (Modifier) -> Unit = { m ->
                    Box(m.background(Color.Black)) {
                        ZoomableBox(
                            modifier = Modifier.fillMaxSize(),
                            onDoubleTap = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                videoFocus = toggleScrubVideoFocus(videoFocus, ScrubVideoFocus.LIVE)
                            },
                        ) {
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
                        PictureTag(
                            if (videoFocus == ScrubVideoFocus.LIVE) "Live · 2× tap to split" else "Live",
                            Modifier.align(Alignment.BottomEnd).padding(6.dp),
                            dot = LiveGreen,
                        )
                    }
                }
                when (videoFocus) {
                    ScrubVideoFocus.SPLIT -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        clip(Modifier.weight(1f).fillMaxHeight())
                        live(Modifier.weight(1f).fillMaxHeight())
                    }
                    ScrubVideoFocus.RECORDED -> clip(Modifier.fillMaxSize())
                    ScrubVideoFocus.LIVE -> live(Modifier.fillMaxSize())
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
            if (videoFocus != ScrubVideoFocus.LIVE) {
                PictureTag(formatDayClock(currentEpochSec), Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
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
                    segments = displaySegments,
                    events = (windowEvents + dayEvents).distinctBy { it.id },
                    selectionStartMs = exportStartMs,
                    selectionEndMs = exportEndMs,
                    onScrubToMs = { epochMs, isDrag ->
                        dragging = isDrag
                        jumpToEpochMs(epochMs, isDrag)
                        if (!isDrag) letGoAtMs = currentEpochMs
                    },
                    onSelectEvent = { ev -> selectAndJumpToEvent(ev) },
                    onPinchZoom = { factor ->
                        if (factor > 1.06f && zoomIndex < SCRUB_ZOOM_LEVELS.lastIndex) zoomIndex++
                        else if (factor < 0.94f && zoomIndex > 0) zoomIndex--
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShButton(
                        shortDayFmt.format(Date(currentEpochMs)),
                        { showDateTimePicker = true },
                        Modifier.background(BgDark, RoundedCornerShape(8.dp)),
                        icon = Icons.Default.CalendarMonth,
                    )
                    // 1-tap timeline zoom out (up to 24h) / zoom in (down to 5s)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(PanelDark)
                            .border(1.dp, UniFiHairline, RoundedCornerShape(8.dp)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clickable(enabled = canZoomOut) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    zoomIndex = (zoomIndex - 1).coerceAtLeast(0)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.Remove,
                                contentDescription = "Zoom out timeline",
                                tint = if (canZoomOut) TextBright else TextMuted.copy(alpha = 0.35f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = zoomLabel,
                            color = TextBright,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    zoomIndex = if (zoomIndex == 0) DEFAULT_SCRUB_ZOOM_INDEX else 0
                                }
                                .padding(horizontal = 6.dp),
                        )
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clickable(enabled = canZoomIn) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    zoomIndex = (zoomIndex + 1).coerceAtMost(SCRUB_ZOOM_LEVELS.lastIndex)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = "Zoom in timeline",
                                tint = if (canZoomIn) TextBright else TextMuted.copy(alpha = 0.35f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    ShButton(
                        "Now",
                        {
                            jumpToEpochMs(System.currentTimeMillis() - 8000L, false)
                            setAllPlaying(true)
                        },
                        variant = ShVariant.Primary,
                    )
                }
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
                        Text(dayGap ?: "Nothing here around this day", color = TextMuted, fontSize = 14.sp)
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
                            Text(dayGap ?: "No plates read around this day", color = TextMuted, fontSize = 14.sp)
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

    fun clipRange(): Pair<Long, Long> = computeClipRangeSec(currentEpochMs, exportStartMs, exportEndMs)

    val tabs: @Composable () -> Unit = {
        ShTabs(ScrubSubTab.entries.map { it.label }, activeSubTab.ordinal, Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
            activeSubTab = ScrubSubTab.entries[it]
        }
    }

    fun toggleTalk() {
        if (talking) {
            talkSession.stop()
            talking = false
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            talking = true
            talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
        } else {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Always-visible Clip In / Out / Save / Share bar: mark any continuous or motion footage!
    val clipInOutRow: @Composable () -> Unit = {
        val hasSelection = exportStartMs != null || exportEndMs != null
        val markedDurSec = if (exportStartMs != null && exportEndMs != null) {
            val (s, e) = clipRange()
            (e - s).coerceAtLeast(2L)
        } else null
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    exportStartMs = currentEpochMs
                    onToast("Clip In set at ${formatPreciseTime(currentEpochMs, false)}")
                },
                color = if (exportStartMs != null) LiveGreen.copy(alpha = 0.18f) else CardDark,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, if (exportStartMs != null) LiveGreen else UniFiHairline),
                modifier = Modifier.weight(1f).height(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                    Text(
                        text = exportStartMs?.let { "In ${formatPreciseTime(it, false)}" } ?: "Set In",
                        color = if (exportStartMs != null) LiveGreen else TextBright,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Surface(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    exportEndMs = currentEpochMs
                    onToast("Clip Out set at ${formatPreciseTime(currentEpochMs, false)}")
                },
                color = if (exportEndMs != null) WarnAmber.copy(alpha = 0.18f) else CardDark,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, if (exportEndMs != null) WarnAmber else UniFiHairline),
                modifier = Modifier.weight(1f).height(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                    Text(
                        text = exportEndMs?.let { "Out ${formatPreciseTime(it, false)}" } ?: "Set Out",
                        color = if (exportEndMs != null) WarnAmber else TextBright,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Surface(
                onClick = {
                    val (s, e) = clipRange()
                    scope.launch {
                        onToast("Saving ${e - s}s clip")
                        MediaSaver.saveClipToGallery(context, site, target.camera, s, e, exportIncludeAudio)?.let(onToast)
                    }
                },
                color = AccentCyan,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(40.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Default.Download, contentDescription = "Save clip", tint = PrimaryFg, modifier = Modifier.size(15.dp))
                    Text(
                        text = if (markedDurSec != null) "Save ${markedDurSec}s" else "Save",
                        color = PrimaryFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            ShIconButton(Icons.Default.Share, "Share clip", {
                val (s, e) = clipRange()
                scope.launch {
                    onToast("Getting the clip ready")
                    MediaSaver.shareClip(context, site, target.camera, s, e, exportIncludeAudio)?.let(onToast)
                }
            })
            if (hasSelection) {
                ShIconButton(Icons.Default.Close, "Clear In/Out", {
                    exportStartMs = null
                    exportEndMs = null
                }, tint = TextMuted)
            }
        }
    }

    val bottomDeck: @Composable ColumnScope.() -> Unit = {
        // Row 1: Always-visible Clip In / Out / Save / Share controls
        clipInOutRow()

        // Row 2: Core Playback & Quick Actions (no cluttered skip-seconds buttons)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            ShIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClose)
            ShButton(
                if (isPlaying && !inGap) "Pause" else "Play",
                { setAllPlaying(!isPlaying || inGap) },
                Modifier.weight(1f),
                ShVariant.Primary,
                if (isPlaying && !inGap) Icons.Default.Pause else Icons.Default.PlayArrow,
            )
            UniFiCtrlBtn(if (speed < 1f) "${speed}x" else "${speed.toInt()}x", Modifier.width(52.dp)) {
                setAllSpeed(when (speed) { 0.25f -> 0.5f; 0.5f -> 1f; 1f -> 2f; 2f -> 4f; else -> 0.25f })
            }
            ShIconButton(
                if (vodMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                if (vodMuted) "Turn sound on" else "Turn sound off",
                { vodMuted = !vodMuted },
                tint = if (vodMuted) TextMuted else TextBright,
            )
            ShIconButton(
                if (talking) Icons.Default.MicOff else Icons.Default.MicNone,
                if (talking) "Stop talking" else "Talk",
                { toggleTalk() },
                tint = if (talking) AlarmRed else TextBright,
            )
        }

        // Row 3: Compact View & Export Tools Strip
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            item { UniFiFilterPill("Day 24h", zoomIndex == 0) { zoomIndex = if (zoomIndex == 0) DEFAULT_SCRUB_ZOOM_INDEX else 0 } }
            item {
                UniFiFilterPill("Rec max", videoFocus == ScrubVideoFocus.RECORDED && !multiCamSync) {
                    videoFocus = toggleScrubVideoFocus(videoFocus, ScrubVideoFocus.RECORDED)
                    multiCamSync = false
                    if (videoFocus == ScrubVideoFocus.RECORDED) activeSubTab = ScrubSubTab.TIMELINE
                }
            }
            item {
                UniFiFilterPill("Live max", videoFocus == ScrubVideoFocus.LIVE && !multiCamSync) {
                    videoFocus = toggleScrubVideoFocus(videoFocus, ScrubVideoFocus.LIVE)
                    multiCamSync = false
                }
            }
            item {
                UniFiFilterPill("4-Cam", multiCamSync) {
                    multiCamSync = !multiCamSync
                    if (multiCamSync) videoFocus = ScrubVideoFocus.SPLIT
                }
            }
            item { UniFiFilterPill(if (exportIncludeAudio) "Clip audio ON" else "Clip silent", false) { exportIncludeAudio = !exportIncludeAudio } }
            item { UniFiFilterPill("Full", false) { onOpenFullScreen(target.camera) } }
            item { UniFiFilterPill("PiP", false) { onEnterPip() } }
        }
    }

    // What stays under a maximized recorded video: always-visible In/Out/Save/Share + clean playback row.
    val smallDeck: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(PanelDark)
                .border(BorderStroke(1.dp, UniFiHairline))
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            clipInOutRow()
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                ShIconButton(Icons.Default.FullscreenExit, "Back to split", { videoFocus = ScrubVideoFocus.SPLIT })
                ShButton(
                    if (isPlaying && !inGap) "Pause" else "Play",
                    { setAllPlaying(!isPlaying || inGap) },
                    Modifier.weight(1f),
                    ShVariant.Primary,
                    if (isPlaying && !inGap) Icons.Default.Pause else Icons.Default.PlayArrow,
                )
                UniFiCtrlBtn(if (speed < 1f) "${speed}x" else "${speed.toInt()}x", Modifier.width(50.dp)) {
                    setAllSpeed(when (speed) { 0.25f -> 0.5f; 0.5f -> 1f; 1f -> 2f; 2f -> 4f; else -> 0.25f })
                }
                ShIconButton(
                    if (vodMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    if (vodMuted) "Turn sound on" else "Turn sound off",
                    { vodMuted = !vodMuted },
                    tint = if (vodMuted) TextMuted else TextBright,
                )
                UniFiFilterPill("Day 24h", zoomIndex == 0) { zoomIndex = if (zoomIndex == 0) DEFAULT_SCRUB_ZOOM_INDEX else 0 }
                UniFiFilterPill("Live", false) { videoFocus = ScrubVideoFocus.LIVE }
            }
        }
    }

    // What stays under a maximized live video inside Scrub: quick return to Split, swap to Recorded, Talk, or Full/PTZ.
    val liveMaxDeck: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().background(PanelDark).border(BorderStroke(1.dp, UniFiHairline)).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShIconButton(Icons.Default.FullscreenExit, "Back to split", { videoFocus = ScrubVideoFocus.SPLIT })
            ShButton("Split", { videoFocus = ScrubVideoFocus.SPLIT }, Modifier.weight(1f))
            ShButton("Recorded", {
                videoFocus = ScrubVideoFocus.RECORDED
                activeSubTab = ScrubSubTab.TIMELINE
            }, Modifier.weight(1f))
            ShButton(
                if (talking) "Stop" else "Talk",
                {
                    if (talking) {
                        talkSession.stop()
                        talking = false
                    } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        talking = true
                        talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
                    } else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                Modifier.weight(1f),
                variant = if (talking) ShVariant.Destructive else ShVariant.Outline,
            )
            ShButton("PTZ", { onOpenFullScreen(target.camera) }, variant = ShVariant.Primary)
        }
    }

    if (isLandscape) {
        if (videoFocus == ScrubVideoFocus.LIVE && !multiCamSync) {
            Column(
                modifier = Modifier.fillMaxSize().background(BgDark).windowInsetsPadding(screenEdges()).imePadding()
            ) {
                Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), content = videoPane)
                liveMaxDeck()
            }
        } else {
            val recMax = videoFocus == ScrubVideoFocus.RECORDED && !multiCamSync
            Row(
                modifier = Modifier.fillMaxSize().background(BgDark).windowInsetsPadding(screenEdges()).imePadding()
            ) {
                Box(Modifier.weight(if (recMax) 2.4f else 1.1f).fillMaxHeight().background(Color.Black), content = videoPane)
                Column(
                    modifier = Modifier.weight(0.9f).fillMaxHeight().background(PanelDark),
                ) {
                    if (!recMax) tabs()
                    Box(Modifier.fillMaxWidth().weight(1f), content = middleContent)
                    if (!recMax) Column(
                        modifier = Modifier.fillMaxWidth().background(PanelDark).border(BorderStroke(1.dp, UniFiHairline)).padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        content = bottomDeck,
                    ) else smallDeck()
                }
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxSize().background(BgDark).windowInsetsPadding(screenEdges()).imePadding()
        ) {
            when {
                videoFocus == ScrubVideoFocus.LIVE && !multiCamSync -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f).background(Color.Black),
                        content = videoPane,
                    )
                    liveMaxDeck()
                }
                videoFocus == ScrubVideoFocus.RECORDED && !multiCamSync -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f).background(Color.Black),
                        content = videoPane,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier.fillMaxWidth().height(200.dp),
                        content = middleContent,
                    )
                    smallDeck()
                }
                else -> {
                    // Top Video Player — compact split so the vertical scrub timeline gets massive room!
                    Box(
                        modifier = Modifier.fillMaxWidth().height(196.dp).background(Color.Black),
                        content = videoPane,
                    )
                    tabs()
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        content = middleContent,
                    )
                    // Bottom-Docked shadcn Thumb Control Deck (2 clean rows + on-demand Clip Trim bar)
                    Column(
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
        }
    }

    if (showDateTimePicker) {
        DateTimeJumpDialog(
            initialEpochSec = currentEpochSec,
            onDismiss = { showDateTimePicker = false },
            onJump = { pickedEpochSec ->
                showDateTimePicker = false
                jumpToEpochMs(pickedEpochSec * 1000L, false)
                letGoAtMs = currentEpochMs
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
        // Counted in dates: an hour before midnight is yesterday at one in the morning.
        val zone = java.time.ZoneId.systemDefault()
        fun day(cal: Calendar) = java.time.Instant.ofEpochMilli(cal.timeInMillis).atZone(zone).toLocalDate().toEpochDay()
        mutableIntStateOf((day(nowCal) - day(initCal)).toInt().coerceIn(0, 6))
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            onClick = { selectedDaysAgo = d },
                            color = if (sel) AccentCyan else CardDark,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, if (sel) AccentCyan else UniFiHairline),
                        ) {
                            Text(lbl, color = if (sel) PrimaryFg else TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp))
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
                                        .height(40.dp)
                                        .clickable(enabled = !isFuture) { selectedHour = h },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = String.format(Locale.US, "%02d", h),
                                            color = if (sel) PrimaryFg else if (isFuture) Color(0x44A1A1AA) else TextBright,
                                            fontSize = 13.sp,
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
                                onClick = { selectedMinute = m },
                                color = if (selectedMinute == m) AccentCyan else CardDark,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, if (selectedMinute == m) AccentCyan else UniFiHairline),
                            ) { Text(":${String.format(Locale.US, "%02d", m)}", color = if (selectedMinute == m) PrimaryFg else TextBright, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 9.dp, vertical = 9.dp)) }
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
        modifier = modifier.height(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
