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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    LPR("LPR", Icons.Default.Badge),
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
private val clipTimeFmt = SimpleDateFormat("h:mm:ss a", Locale.getDefault())
private val lprTimeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

/**
 * UniFi Protect Vertical Scrubber + Verkada Command Tabs + shadcn/ui Dark Zinc Player:
 * - Video pane defaults to Simultaneous Split (Recorded Scrub TOP + Live BOTTOM)
 * - Middle viewport switches seamlessly between:
 *   1. UniFi Vertical Scrolling Timeline (ruler + recording spine + connector lines + live thumbnails)
 *   2. Verkada 2-column Motion / People / Vehicles clip thumbnail grids (timestamp + duration pills)
 *   3. Verkada LPR License Plate Recognition table (vehicle thumb + monospace plate + search)
 * - 100% of buttons & controls are docked in the bottom thumb zone (zero top buttons!)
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
    val windowDurationSec = 7200L // 2-hour smooth sliding window

    val initWindow = remember(target) { computeWindowForEpoch(target.centerEpochSec, windowDurationSec) }
    var windowStart by remember(target) { mutableStateOf(initWindow.first) }
    var windowEnd by remember(target) { mutableStateOf(initWindow.second) }

    var splitMode by remember { mutableStateOf(true) }
    var multiCamSync by remember { mutableStateOf(false) }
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
    var lastLiveSeekWallMs by remember { mutableLongStateOf(0L) }
    var vodBuffering by remember { mutableStateOf(true) }
    var vodError by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }

    var zoomIndex by remember { mutableIntStateOf(0) }
    var exportStartMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportEndMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportIncludeAudio by remember { mutableStateOf(true) }

    // Fetch segments + events for the active 2-hour window
    LaunchedEffect(site.id, target.camera, windowStart, windowEnd) {
        segmentsLoaded = false
        FrigateApi.ensureLogin(site)
        segments = FrigateApi.fetchSegments(site, target.camera, windowStart, windowEnd)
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

    val initialVodSeekMs = ((currentEpochMs - windowStart * 1000L).coerceIn(0L, (windowEnd - windowStart) * 1000L))
    val vodPlayer = remember(site.id, target.camera, windowStart, windowEnd, vodMuted) {
        buildVodPlayer(context, site, target.camera, windowStart, windowEnd, initialVodSeekMs, muteAudio = vodMuted)
    }

    LaunchedEffect(segmentsLoaded, vodPlayer) {
        if (segmentsLoaded && segments.isNotEmpty() && !dragging) {
            val mapped = epochMsToVodMs(currentEpochMs, windowStart, segments, vodPlayer.duration)
            vodPlayer.seekTo(mapped)
        }
    }

    DisposableEffect(vodPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                vodBuffering = (state == Player.STATE_BUFFERING)
                if (state == Player.STATE_READY) vodError = null
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                vodBuffering = false
                vodError = "No recording in this window"
            }
        }
        vodPlayer.addListener(listener)
        onDispose {
            vodPlayer.removeListener(listener)
            vodPlayer.release()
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
    DisposableEffect(extraSyncPlayers) { onDispose { extraSyncPlayers.forEach { it.second.release() } } }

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

    LaunchedEffect(vodPlayer, segments) {
        while (true) {
            if (!dragging && vodPlayer.playbackState == Player.STATE_READY) {
                val pos = vodPlayer.currentPosition.coerceAtLeast(0L)
                currentEpochMs = vodMsToEpochMs(pos, windowStart, segments)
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

        val nowWall = System.currentTimeMillis()
        if (isDrag && nowWall - lastLiveSeekWallMs < 180L) return
        lastLiveSeekWallMs = nowWall

        val vodMs = epochMsToVodMs(clampedEpochMs, windowStart, segments, vodPlayer.duration)
        vodPlayer.setSeekParameters(if (isDrag) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
        vodPlayer.seekTo(vodMs)
        extraSyncPlayers.forEach {
            it.second.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            it.second.seekTo(vodMs)
        }
    }

    fun selectAndJumpToEvent(ev: FrigateEvent) {
        val sMs = ((ev.startTime - 2.0) * 1000.0).toLong().coerceAtLeast(0L)
        val eMs = (((ev.endTime ?: (ev.startTime + 15.0)) + 2.0) * 1000.0).toLong().coerceAtLeast(sMs + 2000L)
        exportStartMs = sMs
        exportEndMs = eMs
        jumpToEpochMs(sMs, false)
        val dur = ((eMs - sMs) / 1000L).coerceAtLeast(2)
        onToast("Selected ${ev.plate ?: ev.label} (${dur}s) — tap Export MP4")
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
                                    Text(
                                        text = "SYNC · ${friendlyCameraName(camId)}",
                                        color = TextBright,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.align(Alignment.TopStart).padding(5.dp).clip(RoundedCornerShape(5.dp)).background(UniFiGlass).border(1.dp, UniFiHairline, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            splitMode -> {
                // DEFAULT: Simultaneous Split (Top = Recorded Scrub, Bottom = Live Feed)
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    // Left/Top Recorded Scrub
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black)) {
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
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center).size(22.dp), strokeWidth = 2.dp, color = AccentCyan)
                        } else if (vodError != null) {
                            Text(vodError!!, color = WarnAmber, fontSize = 10.sp, modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(6.dp)).background(UniFiGlass).padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(5.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(UniFiGlass)
                                .border(1.dp, UniFiHairline, RoundedCornerShape(5.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("SCRUB", color = WarnAmber, fontWeight = FontWeight.Bold, fontSize = 8.5.sp)
                            Text(formatPreciseTime(currentEpochMs, zoomIndex >= 4), color = TextBright, fontWeight = FontWeight.Medium, fontSize = 9.5.sp)
                        }
                    }
                    // Right Simultaneous LIVE Feed
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black)) {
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
                                .align(Alignment.BottomEnd)
                                .padding(5.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(UniFiGlass)
                                .border(1.dp, UniFiHairline, RoundedCornerShape(5.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(LiveGreen))
                            Text("LIVE", color = TextBright, fontWeight = FontWeight.Bold, fontSize = 9.sp)
                        }
                    }
                }
            }
            else -> {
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
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center).size(26.dp), strokeWidth = 2.dp, color = AccentCyan)
                    }
                    // Verkada-style bottom-center timestamp pill
                    Text(
                        text = formatDayClock(currentEpochSec),
                        color = TextBright,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(UniFiGlass)
                            .border(1.dp, UniFiHairline, RoundedCornerShape(6.dp))
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }
        }

        // Passive top-left camera identity pill (ZERO buttons at top!)
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(UniFiGlass)
                .border(1.dp, UniFiHairline, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(LiveGreen))
            Text(activeCamInfo.label, color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
            Text("· ${site.name}", color = TextMuted, fontSize = 10.sp)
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
                // Floating bottom-left Date pill (UniFi Image 2 style!)
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(PanelDark)
                        .border(1.dp, UniFiHairline, RoundedCornerShape(7.dp))
                        .clickable { showDateTimePicker = true }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = "Pick Date", tint = TextBright, modifier = Modifier.size(13.dp))
                    Text(shortDayFmt.format(Date(currentEpochMs)), color = TextBright, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                // Floating bottom-right Jump-to-Now button (UniFi Image 2 style!)
                Surface(
                    color = AccentCyan,
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clickable {
                            val now = System.currentTimeMillis() - 8000L
                            jumpToEpochMs(now, false)
                            setAllPlaying(true)
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(LiveGreen))
                        Text("NOW", color = PrimaryFg, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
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
                        Text("No ${activeSubTab.label.lowercase()} events in last 48h", color = TextMuted, fontSize = 12.sp)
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
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(CardDark)
                                    .border(if (selected) 1.5.dp else 1.dp, if (selected) AccentCyan else UniFiHairline, RoundedCornerShape(8.dp))
                                    .clickable { selectAndJumpToEvent(ev) }
                            ) {
                                AsyncImage(
                                    model = FrigateApi.thumbnailUrl(site, ev.id),
                                    contentDescription = ev.label,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                // Top-left timestamp pill (Verkada style!)
                                Text(
                                    text = clipTimeFmt.format(Date((ev.startTime * 1000.0).toLong())),
                                    color = Color.White,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(5.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color(0xC009090B))
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                                // Bottom-left label/plate pill
                                Text(
                                    text = ev.plate ?: ev.subLabel ?: ev.label.replaceFirstChar { it.uppercase() },
                                    color = if (ev.plate != null) LiveGreen else TextBright,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(5.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color(0xC009090B))
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                                // Bottom-right duration pill ("12s", "25s" Verkada style!)
                                Text(
                                    text = "${dur}s",
                                    color = Color.White,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(5.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color(0xC009090B))
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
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
                            Text("No license plates detected in last 48h", color = TextMuted, fontSize = 12.sp)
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
                                            text = ev.plate ?: ev.subLabel ?: "PLATE",
                                            color = TextBright,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            letterSpacing = 1.sp,
                                        )
                                        if (!ev.subLabel.isNullOrBlank() && ev.subLabel != ev.plate) {
                                            Text(ev.subLabel, color = LiveGreen, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = lprTimeFmt.format(Date((ev.startTime * 1000.0).toLong())),
                                            color = TextBright,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = formatAgo(ev.startTime.toLong()),
                                            color = TextMuted,
                                            fontSize = 10.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    // Bottom-docked Search License Plates input (thumb zone!)
                    OutlinedTextField(
                        value = lprQuery,
                        onValueChange = { lprQuery = it },
                        placeholder = { Text("Search license plates…", fontSize = 12.sp, color = TextMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted, modifier = Modifier.size(16.dp)) },
                        singleLine = true,
                        shape = RoundedCornerShape(8.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = BgDark,
                            unfocusedContainerColor = BgDark,
                            focusedBorderColor = AccentCyan,
                            unfocusedBorderColor = UniFiHairline,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }

    // Bottom-Docked Thumb Control Deck (100% shadcn Dark Zinc, 100% within one-handed reach!)
    val bottomDeck: @Composable ColumnScope.() -> Unit = {
        // 1. Verkada Mode Tabs Strip (Timeline | Motion | People | Vehicles | LPR)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(CardDark)
                .border(1.dp, UniFiHairline, RoundedCornerShape(8.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ScrubSubTab.entries.forEach { tab ->
                val sel = activeSubTab == tab
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (sel) AccentCyan else Color.Transparent)
                        .clickable { activeSubTab = tab }
                        .padding(vertical = 5.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(tab.icon, contentDescription = tab.label, tint = if (sel) PrimaryFg else TextMuted, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(tab.label, color = if (sel) PrimaryFg else TextMuted, fontSize = 10.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
                }
            }
        }

        // 2. Nav + View Modes + Zoom Slider Row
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
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextBright, modifier = Modifier.size(14.dp))
                Text("Back", color = TextBright, fontWeight = FontWeight.Medium, fontSize = 11.sp)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                VideoGlassPill("Split", splitMode && !multiCamSync) { splitMode = !splitMode; if (splitMode) multiCamSync = false }
                VideoGlassPill("4x", multiCamSync) { multiCamSync = !multiCamSync }
                VideoGlassPill("Full", false) { onOpenFullScreen(target.camera) }
                VideoGlassPill("PiP", false) { onEnterPip() }
                // Zoom pill cycles 1h -> 20m -> 5m -> 1m -> 15s -> 5s (Frame)
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable { zoomIndex = (zoomIndex + 1) % VERTICAL_ZOOM_SPANS_MS.size },
                ) {
                    Row(modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Default.ZoomIn, contentDescription = "Zoom", tint = TextMuted, modifier = Modifier.size(12.dp))
                        Text(zoomLabel, color = TextBright, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 3. Effortless Transport Row: -15m | -1m | -10s | ‹1f | [▶/❚❚] | 1f› | +10s | Speed
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            UniFiCtrlBtn("-15m", Modifier.weight(0.95f)) { jumpToEpochMs(currentEpochMs - 900_000L, false) }
            UniFiCtrlBtn("-1m", Modifier.weight(0.8f)) { jumpToEpochMs(currentEpochMs - 60_000L, false) }
            UniFiCtrlBtn("-10s", Modifier.weight(0.85f)) { jumpToEpochMs(currentEpochMs - 10_000L, false) }
            UniFiCtrlBtn("‹1f", Modifier.weight(0.75f)) { setAllPlaying(false); jumpToEpochMs(currentEpochMs - 100L, false) }
            Surface(
                color = AccentCyan,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier.weight(1.05f).height(32.dp).clickable { setAllPlaying(!isPlaying) },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = PrimaryFg,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            UniFiCtrlBtn("1f›", Modifier.weight(0.75f)) { setAllPlaying(false); jumpToEpochMs(currentEpochMs + 100L, false) }
            UniFiCtrlBtn("+10s", Modifier.weight(0.85f)) { jumpToEpochMs(currentEpochMs + 10_000L, false) }
            val spdTxt = if (speed < 1f) "${speed}x" else "${speed.toInt()}x"
            UniFiCtrlBtn(spdTxt, Modifier.weight(0.75f), textColor = WarnAmber) {
                setAllSpeed(when (speed) { 0.25f -> 0.5f; 0.5f -> 1f; 1f -> 2f; 2f -> 4f; else -> 0.25f })
            }
        }

        // 4. Start Here / Finish Here / Audio / Camera Switcher Row
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                color = CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, if (exportStartMs != null) LiveGreen else UniFiHairline),
                modifier = Modifier.weight(1f).clickable {
                    exportStartMs = currentEpochMs
                    if (exportEndMs != null && exportEndMs!! <= currentEpochMs) exportEndMs = currentEpochMs + 30_000L
                    onToast("Start: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
            ) {
                Text(
                    text = exportStartMs?.let { "In ${formatPreciseTime(it, false)}" } ?: "Start Here",
                    color = LiveGreen,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                    maxLines = 1,
                )
            }
            Surface(
                color = CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, if (exportEndMs != null) WarnAmber else UniFiHairline),
                modifier = Modifier.weight(1f).clickable {
                    exportEndMs = currentEpochMs
                    if (exportStartMs != null && exportStartMs!! >= currentEpochMs) exportStartMs = (currentEpochMs - 30_000L).coerceAtLeast(0L)
                    onToast("End: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
            ) {
                Text(
                    text = exportEndMs?.let { "Out ${formatPreciseTime(it, false)}" } ?: "Finish Here",
                    color = WarnAmber,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                    maxLines = 1,
                )
            }
            if (exportStartMs != null || exportEndMs != null) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable { exportStartMs = null; exportEndMs = null },
                ) { Text("✕", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) }
            }
            Surface(
                color = if (exportIncludeAudio) CardDark else DestructiveBg,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, if (exportIncludeAudio) UniFiHairline else AlarmRed.copy(alpha = 0.55f)),
                modifier = Modifier.clickable { exportIncludeAudio = !exportIncludeAudio },
            ) {
                Text(
                    text = if (exportIncludeAudio) "Audio ON" else "Muted",
                    color = TextBright,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }

        // 5. Primary Bottom Actions: Talk + Export MP4 + VOD Audio + Share
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 12.dp),
                modifier = Modifier.weight(1.1f),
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
                Row(modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = TextBright, modifier = Modifier.size(15.dp))
                    Text("Export MP4", color = TextBright, fontWeight = FontWeight.Medium, fontSize = 11.sp)
                }
            }

            Surface(
                color = CardDark,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.size(34.dp).clickable { vodMuted = !vodMuted },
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
                modifier = Modifier.size(34.dp).clickable {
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

    if (isLandscape) {
        Row(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            Box(Modifier.weight(1.1f).fillMaxHeight().background(Color.Black), content = videoPane)
            Column(
                modifier = Modifier.weight(0.9f).fillMaxHeight().background(PanelDark),
            ) {
                Box(Modifier.fillMaxWidth().weight(1f), content = middleContent)
                Column(
                    modifier = Modifier.fillMaxWidth().background(PanelDark).border(BorderStroke(1.dp, UniFiHairline)).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    content = bottomDeck,
                )
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            // Top Video Player (compact 16:9 or side-by-side Split so Vertical Timeline gets tons of vertical room!)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .background(Color.Black),
                content = videoPane,
            )
            // Middle Scrollable UniFi Vertical Timeline / Verkada Grid / LPR Feed
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                content = middleContent,
            )
            // Bottom-Docked shadcn Thumb Control Deck
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PanelDark)
                    .border(BorderStroke(1.dp, UniFiHairline))
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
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
                onToast("Jumped to ${formatDayClock(pickedEpochSec)}")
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
            .padding(horizontal = 7.dp, vertical = 4.dp),
    )
}

@Composable
private fun UniFiCtrlBtn(text: String, modifier: Modifier = Modifier, textColor: Color = TextBright, onClick: () -> Unit) {
    Surface(
        color = CardDark,
        shape = RoundedCornerShape(7.dp),
        border = BorderStroke(1.dp, UniFiHairline),
        modifier = modifier.height(32.dp).clickable { onClick() },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text = text, color = textColor, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
        }
    }
}
