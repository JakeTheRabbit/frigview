package io.frigview.app

import android.net.Uri
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val BgDark = Color(0xFF0A0C10)
val PanelDark = Color(0xFF131720)
val CardDark = Color(0xFF1A202C)
val AccentCyan = Color(0xFF38BDF8)
val LiveGreen = Color(0xFF4ADE80)
val WarnAmber = Color(0xFFFBBF24)
val AlarmRed = Color(0xFFEF4444)
val TextBright = Color(0xFFE8F1FA)
val TextMuted = Color(0xFF94A3B8)

fun formatClock(epochSec: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochSec * 1000L))

fun formatDayClock(epochSec: Long): String =
    SimpleDateFormat("EEE dd MMM · HH:mm:ss", Locale.getDefault()).format(Date(epochSec * 1000L))

fun formatAgo(epochSec: Long): String {
    val diff = (System.currentTimeMillis() / 1000L - epochSec).coerceAtLeast(0)
    return when {
        diff < 60 -> "${diff}s ago"
        diff < 3600 -> "${diff / 60}m ago"
        diff < 86400 -> "${diff / 3600}h ago"
        else -> "${diff / 86400}d ago"
    }
}

@Composable
fun OfflineStatusBanner(
    settings: AppSettings,
    online: Map<String, Boolean>,
) {
    val active = settings.activeSite()
    val activeOnline = online[active.id]
    Column(modifier = Modifier.fillMaxWidth().background(BgDark).statusBarsPadding()) {
        if (active.baseUrl.isNotBlank() && activeOnline == false) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF451A03))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Default.VpnKey, contentDescription = null, tint = WarnAmber, modifier = Modifier.size(15.dp))
                Text(
                    text = "${active.name} unreachable — check LAN / WireGuard (auto-reconnecting)",
                    color = WarnAmber,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun BottomThumbControlBar(
    settings: AppSettings,
    online: Map<String, Boolean>,
    onSwitchSite: (String) -> Unit,
    onToggleMode: () -> Unit,
    onCycleGrid: () -> Unit,
    onRefresh: () -> Unit,
) {
    Surface(color = PanelDark, tonalElevation = 2.dp) {
        Column {
            HorizontalDivider(color = Color(0xFF232B3A))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Dynamic scrollable Frigate instance pills (1, 2, 3+ instances)
                LazyRow(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(CardDark)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(settings.sites, key = { it.id }) { site ->
                        val selected = settings.activeSiteId == site.id
                        val isUp = online[site.id] == true
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) AccentCyan else Color.Transparent)
                                .clickable { onSwitchSite(site.id) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isUp) {
                                            if (selected) Color(0xFF064E3B) else LiveGreen
                                        } else Color(0xFF64748B)
                                    )
                            )
                            Text(
                                text = site.name,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = if (selected) BgDark else TextBright,
                                maxLines = 1,
                            )
                        }
                    }
                }

                val isNight = settings.securityMode == SecurityMode.NIGHT
                Surface(
                    color = if (isNight) Color(0xFF991B1B) else CardDark,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable { onToggleMode() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (isNight) Icons.Default.Nightlight else Icons.Default.WbSunny,
                            contentDescription = null,
                            tint = if (isNight) Color.White else WarnAmber,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (isNight) "Night" else "Day",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isNight) Color.White else TextBright,
                        )
                    }
                }

                IconButton(onClick = onCycleGrid, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.GridView, contentDescription = "Grid", tint = TextBright, modifier = Modifier.size(19.dp))
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = TextMuted, modifier = Modifier.size(19.dp))
                }
            }
        }
    }
}

@Composable
fun SwipeableLiveWallScreen(
    settings: AppSettings,
    cameras: Map<String, List<CameraInfo>>,
    events: Map<String, List<FrigateEvent>>,
    activeMotion: Map<String, Map<String, List<String>>>,
    reconnectEpoch: Int,
    onSwitchSite: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenScrub: (String, String, Long) -> Unit,
    onOpenFullScreen: (String, String) -> Unit,
) {
    val sites = settings.sites
    val activeIdx = sites.indexOfFirst { it.id == settings.activeSiteId }.coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = activeIdx, pageCount = { sites.size.coerceAtLeast(1) })

    LaunchedEffect(activeIdx, sites.size) {
        if (activeIdx in 0 until sites.size && pagerState.currentPage != activeIdx) {
            pagerState.animateScrollToPage(activeIdx)
        }
    }
    LaunchedEffect(pagerState.currentPage, sites) {
        val site = sites.getOrNull(pagerState.currentPage)
        if (site != null && settings.activeSiteId != site.id) {
            onSwitchSite(site.id)
        }
    }

    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
        val site = sites.getOrNull(page) ?: settings.activeSite()
        LiveWallPage(
            site = site,
            cameras = cameras[site.id].orEmpty(),
            events = events[site.id].orEmpty(),
            motion = activeMotion[site.id].orEmpty(),
            gridColumns = settings.gridColumns,
            autoBringToTop = settings.autoBringActiveToTop,
            reconnectEpoch = reconnectEpoch,
            onOpenSettings = onOpenSettings,
            onOpenScrub = { cam, ts -> onOpenScrub(site.id, cam, ts) },
            onOpenFullScreen = { cam -> onOpenFullScreen(site.id, cam) },
        )
    }
}

@Composable
private fun LiveWallPage(
    site: SiteConfig,
    cameras: List<CameraInfo>,
    events: List<FrigateEvent>,
    motion: Map<String, List<String>>,
    gridColumns: Int,
    autoBringToTop: Boolean,
    reconnectEpoch: Int,
    onOpenSettings: () -> Unit,
    onOpenScrub: (String, Long) -> Unit,
    onOpenFullScreen: (String) -> Unit,
) {
    var selectedGroup by remember(site.id) { mutableStateOf("All") }
    val allGroups = remember(cameras) {
        val gs = linkedSetOf("All")
        if (cameras.any { it.isOutdoor }) gs.add("Outdoor")
        cameras.forEach { c -> c.groups.forEach { gs.add(it) } }
        gs.toList()
    }
    val filtered = remember(cameras, selectedGroup, motion, autoBringToTop) {
        val base = when (selectedGroup) {
            "All" -> cameras
            "Outdoor" -> cameras.filter { it.isOutdoor }.ifEmpty { cameras }
            else -> cameras.filter { selectedGroup in it.groups }
        }
        if (autoBringToTop && motion.isNotEmpty()) {
            base.sortedByDescending { if (motion[it.id].orEmpty().isNotEmpty()) 1 else 0 }
        } else base
    }

    Column(modifier = Modifier.fillMaxSize().background(BgDark)) {
        if (site.baseUrl.isBlank()) {
            Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp), contentAlignment = Alignment.Center) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = PanelDark),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.4f)),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(44.dp))
                        Text("Welcome to FrigView", color = TextBright, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Connect your Frigate NVR (and optional Home Assistant) to stream cameras natively with hardware acceleration.",
                            color = TextMuted,
                            fontSize = 13.sp,
                        )
                        Button(
                            onClick = onOpenSettings,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = BgDark),
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Configure Frigate", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Connecting to ${site.name}…", color = TextBright, fontSize = 15.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(site.baseUrl, color = TextMuted, fontSize = 12.sp)
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridColumns),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                items(filtered, key = { "${site.id}:${it.id}" }) { cam ->
                    CameraLiveCard(
                        site = site,
                        camera = cam,
                        activeLabels = motion[cam.id].orEmpty(),
                        reconnectEpoch = reconnectEpoch,
                        onClick = { onOpenScrub(cam.id, System.currentTimeMillis() / 1000L - 45) },
                        onDoubleClick = { onOpenFullScreen(cam.id) },
                    )
                }
            }
        }

        if (events.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PanelDark)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(events.take(15), key = { it.id }) { ev ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CardDark),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .width(120.dp)
                            .height(66.dp)
                            .clickable { onOpenScrub(ev.camera, ev.startTime.toLong() - 5) },
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            AsyncImage(
                                model = FrigateApi.thumbnailUrl(site, ev.id),
                                contentDescription = ev.label,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .fillMaxWidth()
                                    .background(Color(0xB8000000))
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "${friendlyCameraName(ev.camera)} · ${ev.label}",
                                    color = TextBright,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (allGroups.size > 1) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PanelDark)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(allGroups) { grp ->
                    val sel = selectedGroup == grp
                    FilterChip(
                        selected = sel,
                        onClick = { selectedGroup = grp },
                        label = { Text(grp.replace('_', ' '), fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AccentCyan,
                            selectedLabelColor = BgDark,
                            containerColor = CardDark,
                            labelColor = TextBright,
                        ),
                    )
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun CameraLiveCard(
    site: SiteConfig,
    camera: CameraInfo,
    activeLabels: List<String>,
    reconnectEpoch: Int,
    onClick: () -> Unit,
    onDoubleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isMoving = activeLabels.isNotEmpty()
    val hasPerson = "person" in activeLabels
    val borderColor = when {
        hasPerson -> AlarmRed
        isMoving -> WarnAmber
        else -> Color(0xFF263042)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(if (isMoving) 2.dp else 1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 10.5f)
            .combinedClickable(onClick = onClick, onDoubleClick = onDoubleClick),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PanelDark)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (hasPerson) AlarmRed else if (isMoving) WarnAmber else LiveGreen)
                )
                Text(
                    text = camera.label,
                    color = TextBright,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isMoving) {
                    Text(
                        text = activeLabels.joinToString(" ").uppercase(),
                        color = if (hasPerson) AlarmRed else WarnAmber,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = "Fullscreen",
                        tint = AccentCyan,
                        modifier = Modifier.size(16.dp).clickable { onDoubleClick() },
                    )
                }
            }
            LiveCameraPlayer(
                site = site,
                streamName = camera.subStream,
                modifier = Modifier.fillMaxWidth().weight(1f),
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
            )
        }
    }
}

@Composable
fun OutdoorSecurityScreen(
    site: SiteConfig,
    cameras: List<CameraInfo>,
    motion: Map<String, List<String>>,
    haState: HaSecuritySnapshot,
    reconnectEpoch: Int,
    onOpenSettings: () -> Unit,
    onToggleAlarms: () -> Unit,
    onToggleFloodlights: () -> Unit,
    onToggleIndoorLights: () -> Unit,
    onToggleLock: () -> Unit,
    onSpeakTts: (String) -> Unit,
    onOpenScrub: (String, Long) -> Unit,
    onOpenFullScreen: (String) -> Unit,
) {
    val outdoorCams = remember(cameras) { cameras.filter { it.isOutdoor }.ifEmpty { cameras.take(6) } }
    val hasHa = site.haUrl.isNotBlank() && site.haToken.isNotBlank()

    Column(modifier = Modifier.fillMaxSize().background(BgDark)) {
        if (outdoorCams.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("No cameras loaded for ${site.name}", color = TextMuted, fontSize = 14.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(outdoorCams, key = { "sec:${site.id}:${it.id}" }) { cam ->
                    CameraLiveCard(
                        site = site,
                        camera = cam,
                        activeLabels = motion[cam.id].orEmpty(),
                        reconnectEpoch = reconnectEpoch,
                        onClick = { onOpenScrub(cam.id, System.currentTimeMillis() / 1000L - 45) },
                        onDoubleClick = { onOpenFullScreen(cam.id) },
                    )
                }
            }
        }

        // Bottom-docked Home Assistant Security Controls
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelDark),
            shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
            border = BorderStroke(1.dp, if (haState.alarmsOn) AlarmRed else Color(0xFF283244)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${site.name} Home Assistant Controls",
                        color = TextBright,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (!hasHa) {
                        TextButton(onClick = onOpenSettings, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                            Text("Connect HA", color = AccentCyan, fontSize = 12.sp)
                        }
                    } else {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (haState.connected) LiveGreen else Color(0xFF64748B)))
                        Spacer(Modifier.width(5.dp))
                        Text(if (haState.connected) "HA Connected" else "Connecting…", color = TextMuted, fontSize = 11.sp)
                    }
                }

                if (hasHa) {
                    haState.alarmPanelState?.let { st ->
                        StatusBadge("Alarm Panel: $st", if (st.contains("armed")) LiveGreen else TextMuted)
                    }

                    if (site.ttsScriptEntity.isNotBlank()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(listOf("Can I help you?", "Please leave delivery at the door.", "You are being recorded.")) { msg ->
                                AssistChip(
                                    onClick = { onSpeakTts(msg) },
                                    leadingIcon = { Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(14.dp)) },
                                    label = { Text(msg, fontSize = 11.sp, color = TextBright) },
                                )
                            }
                        }
                    }

                    if (site.indoorLightsEntity.isNotBlank() || site.lockEntity.isNotBlank()) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (site.indoorLightsEntity.isNotBlank()) {
                                FilledTonalButton(
                                    onClick = onToggleIndoorLights,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = if (haState.indoorLightsOn) WarnAmber else CardDark,
                                        contentColor = if (haState.indoorLightsOn) BgDark else TextBright,
                                    ),
                                ) { Text(if (haState.indoorLightsOn) "Indoor Lights ON" else "Indoor Lights", fontSize = 11.sp) }
                            }
                            if (site.lockEntity.isNotBlank()) {
                                FilledTonalButton(
                                    onClick = onToggleLock,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = if (haState.lockLocked == false) AlarmRed else CardDark,
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Icon(if (haState.lockLocked == false) Icons.Default.LockOpen else Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (haState.lockLocked == false) "Unlocked" else "Locked", fontSize = 11.sp)
                                }
                            }
                        }
                    }

                    if (site.alarmsEntity.isNotBlank() || site.floodlightsEntity.isNotBlank()) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (site.alarmsEntity.isNotBlank()) {
                                Button(
                                    onClick = onToggleAlarms,
                                    enabled = !haState.busy,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (haState.alarmsOn) AlarmRed else Color(0xFF451A1E),
                                        contentColor = Color.White,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f).height(48.dp),
                                ) {
                                    Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(if (haState.alarmsOn) "ALARMS ON — STOP" else "ALARMS OFF", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                            if (site.floodlightsEntity.isNotBlank()) {
                                Button(
                                    onClick = onToggleFloodlights,
                                    enabled = !haState.busy,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (haState.floodlightsOn) WarnAmber else Color(0xFF332C1A),
                                        contentColor = if (haState.floodlightsOn) BgDark else WarnAmber,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f).height(48.dp),
                                ) {
                                    Icon(Icons.Default.LightMode, contentDescription = null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(if (haState.floodlightsOn) "FLOODLIGHTS ON" else "FLOODLIGHTS OFF", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String, color: Color) {
    Surface(
        color = CardDark,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
    ) {
        Text(text = text, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
    }
}

@Composable
fun AlertsInboxScreen(
    settings: AppSettings,
    onScrub: (String, String, Long) -> Unit,
    onAllowCar: (PendingAlert) -> Unit,
    onDismiss: (String) -> Unit,
    onDismissAll: () -> Unit,
) {
    var filterSiteId by remember { mutableStateOf<String?>(null) }
    val alerts = remember(settings.pendingAlerts, filterSiteId) {
        if (filterSiteId == null) settings.pendingAlerts
        else settings.pendingAlerts.filter { it.siteId == filterSiteId }
    }

    Column(Modifier.fillMaxSize().background(BgDark)) {
        if (alerts.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = LiveGreen, modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("No unacknowledged alerts", color = TextBright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("Approaches stay here until you dismiss them.", color = TextMuted, fontSize = 12.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(alerts, key = { it.id }) { alert ->
                    val border = if (alert.isPerson) AlarmRed else WarnAmber
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CardDark),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.5.dp, border),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(color = AccentCyan, shape = RoundedCornerShape(4.dp)) {
                                    Text(
                                        text = (alert.siteName.ifBlank { settings.siteById(alert.siteId)?.name ?: alert.siteId }).uppercase(),
                                        color = BgDark,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(alert.kindLabel, color = border, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                Text("${formatClock(alert.timestampSec)} · ${formatAgo(alert.timestampSec)}", color = TextMuted, fontSize = 11.sp)
                            }
                            Text(friendlyCameraName(alert.camera), color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            if (!alert.thumbPath.isNullOrBlank() && File(alert.thumbPath).exists()) {
                                AsyncImage(
                                    model = File(alert.thumbPath),
                                    contentDescription = alert.kindLabel,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)),
                                )
                            }
                            if (!alert.description.isNullOrBlank()) Text(alert.description, color = TextMuted, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onScrub(alert.siteId, alert.camera, alert.timestampSec - 5) },
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = BgDark),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) { Text("Scrub", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                                if (!alert.isPerson) {
                                    OutlinedButton(onClick = { onAllowCar(alert) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                                        Text("Allow Car", color = TextBright, fontSize = 12.sp)
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { onDismiss(alert.id) }) { Text("Dismiss", color = AlarmRed, fontSize = 12.sp) }
                            }
                        }
                    }
                }
            }
        }

        // Bottom thumb bar: instance filters + Dismiss All
        Row(
            modifier = Modifier.fillMaxWidth().background(PanelDark).padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LazyRow(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(selected = filterSiteId == null, onClick = { filterSiteId = null }, label = { Text("All", fontSize = 12.sp) })
                }
                items(settings.sites, key = { it.id }) { s ->
                    FilterChip(selected = filterSiteId == s.id, onClick = { filterSiteId = s.id }, label = { Text(s.name, fontSize = 12.sp) })
                }
            }
            if (settings.pendingAlerts.isNotEmpty()) {
                TextButton(onClick = onDismissAll) { Text("Dismiss All", color = AlarmRed, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun SplitScrubOverlay(
    target: ScrubTarget,
    site: SiteConfig,
    cameras: List<CameraInfo>,
    haState: HaSecuritySnapshot,
    reconnectEpoch: Int,
    onSelectCamera: (String) -> Unit,
    onOpenFullScreen: (String) -> Unit,
    onToggleAlarms: () -> Unit,
    onToggleFloodlights: () -> Unit,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var windowStart by remember(target) { mutableStateOf(target.centerEpochSec - 1800L) }
    val windowDurationSec = 3600L
    val windowEnd = windowStart + windowDurationSec

    var segments by remember(site.id, target.camera, windowStart) { mutableStateOf<List<RecordingSegment>>(emptyList()) }
    var windowEvents by remember(site.id, target.camera, windowStart) { mutableStateOf<List<FrigateEvent>>(emptyList()) }

    LaunchedEffect(site.id, target.camera, windowStart) {
        segments = FrigateApi.fetchSegments(site, target.camera, windowStart, windowEnd)
        windowEvents = FrigateApi.fetchEventsInRange(site, target.camera, windowStart, windowEnd).sortedBy { it.startTime }
    }

    val initialSeekMs = ((target.centerEpochSec - windowStart).coerceIn(0, windowDurationSec) * 1000L)
    val vodPlayer = remember(site.id, target.camera, windowStart) {
        buildVodPlayer(context, site, target.camera, windowStart, windowEnd, initialSeekMs)
    }

    var isPlaying by remember { mutableStateOf(true) }
    var speed by remember { mutableStateOf(1f) }
    var positionMs by remember { mutableStateOf(initialSeekMs) }
    var durationMs by remember { mutableStateOf(windowDurationSec * 1000L) }
    var dragging by remember { mutableStateOf(false) }
    var exportStartSec by remember(site.id, target.camera) { mutableStateOf<Long?>(null) }
    var exportEndSec by remember(site.id, target.camera) { mutableStateOf<Long?>(null) }
    var exportIncludeAudio by remember { mutableStateOf(true) }

    LaunchedEffect(vodPlayer) {
        while (true) {
            if (!dragging) {
                positionMs = vodPlayer.currentPosition.coerceAtLeast(0L)
                val d = vodPlayer.duration
                if (d > 0) durationMs = d
                isPlaying = vodPlayer.isPlaying
            }
            delay(250)
        }
    }
    DisposableEffect(vodPlayer) { onDispose { vodPlayer.release() } }

    val currentEpochSec = windowStart + positionMs / 1000L
    val activeCamInfo = cameras.firstOrNull { it.id == target.camera }
        ?: CameraInfo(target.camera, friendlyCameraName(target.camera), "${target.camera}_sub", target.camera, true)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Box(modifier = Modifier.fillMaxWidth().weight(0.36f).background(Color.Black)) {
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
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xA60A0C10))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("SCRUB", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text("${activeCamInfo.label} · ${formatDayClock(currentEpochSec)}", color = TextBright, fontSize = 11.sp)
            }
        }

        Spacer(Modifier.height(3.dp))

        Box(modifier = Modifier.fillMaxWidth().weight(0.32f).background(Color.Black)) {
            ZoomableBox(modifier = Modifier.fillMaxSize(), onDoubleTap = { onOpenFullScreen(target.camera) }) {
                LiveCameraPlayer(
                    site = site,
                    streamName = activeCamInfo.subStream,
                    modifier = Modifier.fillMaxSize(),
                    fillCrop = false,
                    reconnectEpoch = reconnectEpoch,
                )
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xA60A0C10))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(LiveGreen))
                Text("LIVE · ${activeCamInfo.label}", color = TextBright, fontWeight = FontWeight.Bold, fontSize = 10.sp)
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().background(PanelDark).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            EventMarkedTimelineBar(
                windowStartSec = windowStart,
                windowDurationSec = windowDurationSec,
                segments = segments,
                events = windowEvents,
                currentEpochSec = currentEpochSec,
                selectionStartSec = exportStartSec,
                selectionEndSec = exportEndSec,
            )
            Slider(
                value = (positionMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                onValueChange = { frac -> dragging = true; positionMs = (frac * durationMs).toLong() },
                onValueChangeFinished = { vodPlayer.seekTo(positionMs); dragging = false },
                colors = SliderDefaults.colors(thumbColor = AccentCyan, activeTrackColor = AccentCyan),
                modifier = Modifier.height(28.dp),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        val prev = windowEvents.lastOrNull { it.startTime.toLong() < currentEpochSec - 3 }
                        if (prev != null) vodPlayer.seekTo(((prev.startTime.toLong() - 3 - windowStart).coerceAtLeast(0L)) * 1000L)
                        else onToast("No earlier event in this hour")
                    },
                    modifier = Modifier.size(34.dp),
                ) { Icon(Icons.Default.SkipPrevious, contentDescription = "Prev Event", tint = WarnAmber) }
                TextButton(onClick = { vodPlayer.seekTo((vodPlayer.currentPosition - 10_000L).coerceAtLeast(0L)) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("-10s", color = TextBright, fontSize = 12.sp)
                }
                FilledIconButton(
                    onClick = { if (vodPlayer.isPlaying) vodPlayer.pause() else vodPlayer.play() },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentCyan, contentColor = BgDark),
                    modifier = Modifier.size(38.dp),
                ) { Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play/Pause") }
                TextButton(onClick = { vodPlayer.seekTo(vodPlayer.currentPosition + 10_000L) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("+10s", color = TextBright, fontSize = 12.sp)
                }
                IconButton(
                    onClick = {
                        val next = windowEvents.firstOrNull { it.startTime.toLong() > currentEpochSec + 3 }
                        if (next != null) vodPlayer.seekTo(((next.startTime.toLong() - 3 - windowStart).coerceAtLeast(0L)) * 1000L)
                        else onToast("No later event in this hour")
                    },
                    modifier = Modifier.size(34.dp),
                ) { Icon(Icons.Default.SkipNext, contentDescription = "Next Event", tint = WarnAmber) }
                TextButton(
                    onClick = {
                        speed = when (speed) { 1f -> 2f; 2f -> 4f; else -> 1f }
                        vodPlayer.playbackParameters = PlaybackParameters(speed)
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) { Text("${speed.toInt()}x", color = WarnAmber, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                item { AssistChip(onClick = { windowStart -= 3600L }, label = { Text("← 1h", fontSize = 11.sp, color = TextBright) }) }
                item { AssistChip(onClick = { windowStart += 3600L }, label = { Text("1h →", fontSize = 11.sp, color = TextBright) }) }
                items((0..6).toList()) { d ->
                    val lbl = when (d) { 0 -> "Today"; 1 -> "Yesterday"; else -> "-${d}d" }
                    AssistChip(onClick = { windowStart = (System.currentTimeMillis() / 1000L - d * 86_400L) - 3600L }, label = { Text(lbl, fontSize = 11.sp, color = AccentCyan) })
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(cameras.filter { it.isOutdoor }.ifEmpty { cameras }) { c ->
                    FilterChip(selected = c.id == target.camera, onClick = { onSelectCamera(c.id) }, label = { Text(c.label, fontSize = 11.sp) })
                }
            }

            // Clip Export Range Selector: Set Start, Set End, Clear, With/Without Audio toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = {
                        exportStartSec = currentEpochSec
                        if (exportEndSec != null && exportEndSec!! <= currentEpochSec) {
                            exportEndSec = currentEpochSec + 30
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (exportStartSec != null) Color(0xFF14532D) else CardDark,
                        contentColor = if (exportStartSec != null) LiveGreen else TextBright,
                    ),
                ) {
                    Text(
                        text = exportStartSec?.let { "In ${formatClock(it)}" } ?: "Set Start",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                FilledTonalButton(
                    onClick = {
                        exportEndSec = currentEpochSec
                        if (exportStartSec != null && exportStartSec!! >= currentEpochSec) {
                            exportStartSec = currentEpochSec - 30
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (exportEndSec != null) Color(0xFF164E63) else CardDark,
                        contentColor = if (exportEndSec != null) AccentCyan else TextBright,
                    ),
                ) {
                    Text(
                        text = exportEndSec?.let { "Out ${formatClock(it)}" } ?: "Set End",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (exportStartSec != null || exportEndSec != null) {
                    TextButton(
                        onClick = { exportStartSec = null; exportEndSec = null },
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text("Clear", color = TextMuted, fontSize = 10.sp) }
                }
                Spacer(Modifier.weight(1f))
                FilledTonalButton(
                    onClick = { exportIncludeAudio = !exportIncludeAudio },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (exportIncludeAudio) CardDark else Color(0xFF451A1E),
                        contentColor = if (exportIncludeAudio) LiveGreen else WarnAmber,
                    ),
                ) {
                    Text(
                        text = if (exportIncludeAudio) "Audio: ON" else "No Audio",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Back", fontSize = 11.sp)
                }
                if (site.haToken.isNotBlank() && site.floodlightsEntity.isNotBlank()) {
                    FilledTonalButton(
                        onClick = onToggleFloodlights,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (haState.floodlightsOn) WarnAmber else CardDark,
                            contentColor = if (haState.floodlightsOn) BgDark else WarnAmber,
                        ),
                    ) { Text(if (haState.floodlightsOn) "Lights ON" else "Lights", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
                if (site.haToken.isNotBlank() && site.alarmsEntity.isNotBlank()) {
                    FilledTonalButton(
                        onClick = onToggleAlarms,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (haState.alarmsOn) AlarmRed else Color(0xFF451A1E),
                            contentColor = Color.White,
                        ),
                    ) { Text(if (haState.alarmsOn) "STOP" else "Alarm", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { onOpenFullScreen(target.camera) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Fullscreen, contentDescription = "Full screen", tint = AccentCyan, modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = {
                        val s = exportStartSec ?: (currentEpochSec - 15)
                        val e = exportEndSec ?: (currentEpochSec + 45)
                        val dur = (maxOf(s, e) - minOf(s, e)).coerceAtLeast(2)
                        scope.launch {
                            onToast("Exporting ${dur}s clip (${if (exportIncludeAudio) "with audio" else "muted"})…")
                            val r = MediaSaver.saveClipToGallery(context, site, target.camera, s, e, exportIncludeAudio)
                            onToast(if (r.isSuccess) "Saved MP4 to Movies/FrigView" else "Clip export failed")
                        }
                    },
                    modifier = Modifier.size(34.dp),
                ) { Icon(Icons.Default.Download, contentDescription = "Export Clip", tint = TextBright, modifier = Modifier.size(20.dp)) }
                IconButton(
                    onClick = {
                        val s = exportStartSec ?: (currentEpochSec - 15)
                        val e = exportEndSec ?: (currentEpochSec + 45)
                        val dur = (maxOf(s, e) - minOf(s, e)).coerceAtLeast(2)
                        scope.launch {
                            onToast("Preparing ${dur}s clip (${if (exportIncludeAudio) "with audio" else "muted"})…")
                            val r = MediaSaver.shareClip(context, site, target.camera, s, e, exportIncludeAudio)
                            if (r.isFailure) onToast("Share clip failed")
                        }
                    },
                    modifier = Modifier.size(34.dp),
                ) { Icon(Icons.Default.Share, contentDescription = "Share Clip", tint = TextBright, modifier = Modifier.size(20.dp)) }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    settings: AppSettings,
    cameras: Map<String, List<CameraInfo>>,
    onAddSite: (String) -> Unit,
    onRemoveSite: (String) -> Unit,
    onSaveSite: (SiteConfig) -> Unit,
    onToggleAutoTop: () -> Unit,
    onUpdateNotif: ((NotificationPrefs) -> NotificationPrefs) -> Unit,
    onAddPlate: (String, String) -> Unit,
    onRemovePlate: (String) -> Unit,
    onCaptureParked: (String, String, String) -> Unit,
    onImportPhoto: (Uri, String) -> Unit,
    onRemoveCar: (String) -> Unit,
) {
    var newSiteName by remember { mutableStateOf("") }
    var plateInput by remember { mutableStateOf("") }
    var plateLabelInput by remember { mutableStateOf("") }
    var carLabelInput by remember { mutableStateOf("") }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onImportPhoto(uri, carLabelInput)
            carLabelInput = ""
        }
    }

    val prefs = settings.notifPrefs

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgDark),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Frigate Instances Manager (Add / Edit / Remove any number of Frigate servers!)
        item {
            Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Frigate Instances (${settings.sites.size})", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Add as many Frigate NVR servers as you like (Home, Work, Cabin, etc.).", color = TextMuted, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newSiteName,
                            onValueChange = { newSiteName = it },
                            label = { Text("New Instance Name") },
                            placeholder = { Text("e.g. Home, Work, Garage") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(onClick = {
                            onAddSite(newSiteName)
                            newSiteName = ""
                        }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add")
                        }
                    }
                }
            }
        }

        items(settings.sites, key = { it.id }) { site ->
            SiteEditorCard(
                site = site,
                canRemove = settings.sites.size > 1,
                onSave = onSaveSite,
                onRemove = { onRemoveSite(site.id) },
            )
        }

        // 2. Smart Notifications & Live Wall Behavior
        item {
            Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Live Wall & Smart Notifications", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    SettingSwitch("Auto-Bring Active Cameras to Top", "Float cameras with moving person/car to top of grid", settings.autoBringActiveToTop) { onToggleAutoTop() }
                    HorizontalDivider(color = CardDark)
                    SettingSwitch("Background Alert Monitor", "Polls enabled Frigate instances for security alerts", prefs.enabled) { v -> onUpdateNotif { it.copy(enabled = v) } }
                    SettingSwitch("Outdoor Cameras Only", "Ignore indoor motion", prefs.outdoorOnly) { v -> onUpdateNotif { it.copy(outdoorOnly = v) } }
                    SettingSwitch("Alert on People", null, prefs.peopleEnabled) { v -> onUpdateNotif { it.copy(peopleEnabled = v) } }
                    SettingSwitch("Alert on Unknown Vehicles", "Filters out allowed plates & parked cars", prefs.vehiclesEnabled) { v -> onUpdateNotif { it.copy(vehiclesEnabled = v) } }
                    SettingSwitch("Night Mode Only", "18:00–06:00 or when Night Mode is armed", prefs.nightModeOnly) { v -> onUpdateNotif { it.copy(nightModeOnly = v) } }
                    SettingSwitch("Gentle Notification Sound", null, prefs.gentleSound) { v -> onUpdateNotif { it.copy(gentleSound = v) } }
                    SettingSwitch("Vibrate", null, prefs.vibrate) { v -> onUpdateNotif { it.copy(vibrate = v) } }

                    val activeSite = settings.activeSite()
                    val activeCams = cameras[activeSite.id].orEmpty()
                    if (activeCams.isNotEmpty()) {
                        Text("Mute Specific Cameras on ${activeSite.name}:", color = TextMuted, fontSize = 12.sp)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(activeCams) { cam ->
                                val key = "${activeSite.id}:${cam.id}"
                                val muted = prefs.mutedCameras.contains(key)
                                FilterChip(
                                    selected = muted,
                                    onClick = {
                                        onUpdateNotif { p ->
                                            val next = if (muted) p.mutedCameras - key else p.mutedCameras + key
                                            p.copy(mutedCameras = next)
                                        }
                                    },
                                    label = { Text(if (muted) "Muted: ${cam.label}" else cam.label, fontSize = 11.sp) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Allowed Vehicles
        item {
            val activeSite = settings.activeSite()
            val activeCams = cameras[activeSite.id].orEmpty()
            Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Allowed Vehicles (No Alerts)", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = plateInput, onValueChange = { plateInput = it }, label = { Text("Plate") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = plateLabelInput, onValueChange = { plateLabelInput = it }, label = { Text("Label") }, singleLine = true, modifier = Modifier.weight(1.2f))
                        Button(onClick = {
                            if (plateInput.isNotBlank()) {
                                onAddPlate(plateInput, plateLabelInput)
                                plateInput = ""
                                plateLabelInput = ""
                            }
                        }) { Text("Add") }
                    }
                    settings.allowedPlates.forEach { ap ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(ap.plate, color = AccentCyan, fontWeight = FontWeight.Bold)
                            if (ap.label.isNotBlank()) Text("  —  ${ap.label}", color = TextBright)
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { onRemovePlate(ap.plate) }) { Text("Remove", color = AlarmRed, fontSize = 12.sp) }
                        }
                    }
                    HorizontalDivider(color = CardDark)
                    OutlinedTextField(value = carLabelInput, onValueChange = { carLabelInput = it }, label = { Text("Car / Parked Car Label (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(
                        onClick = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pick Car Photo from Gallery")
                    }
                    if (activeCams.isNotEmpty()) {
                        Text("Ignore Parked Car on ${activeSite.name}:", color = TextMuted, fontSize = 12.sp)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(activeCams.filter { it.isOutdoor }.ifEmpty { activeCams }) { cam ->
                                OutlinedButton(onClick = { onCaptureParked(activeSite.id, cam.id, carLabelInput); carLabelInput = "" }) {
                                    Text("+ ${cam.label}", fontSize = 11.sp, color = TextBright)
                                }
                            }
                        }
                    }
                    settings.allowedCars.forEach { car ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CardDark).padding(6.dp),
                        ) {
                            if (car.imagePath.isNotBlank() && File(car.imagePath).exists()) {
                                AsyncImage(model = File(car.imagePath), contentDescription = car.label, contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp, 40.dp).clip(RoundedCornerShape(4.dp)))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(car.label, color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(if (car.isParked) "Parked · ${car.camera?.let(::friendlyCameraName) ?: ""}" else "Reference Car Image", color = TextMuted, fontSize = 11.sp)
                            }
                            TextButton(onClick = { onRemoveCar(car.id) }) { Text("Remove", color = AlarmRed, fontSize = 11.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, color = TextMuted, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SiteEditorCard(
    site: SiteConfig,
    canRemove: Boolean,
    onSave: (SiteConfig) -> Unit,
    onRemove: () -> Unit,
) {
    var draft by remember(site) { mutableStateOf(site) }
    var outdoorCsv by remember(site) { mutableStateOf(site.outdoorCameras.joinToString(", ")) }
    var showHaFields by remember(site.id) { mutableStateOf(site.haUrl.isNotBlank() || site.haToken.isNotBlank()) }

    Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(draft.name.ifBlank { "Frigate Instance" }, color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                if (canRemove) {
                    TextButton(onClick = onRemove) { Text("Remove", color = AlarmRed, fontSize = 12.sp) }
                }
            }
            OutlinedTextField(
                value = draft.name,
                onValueChange = { draft = draft.copy(name = it) },
                label = { Text("Instance Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.baseUrl,
                onValueChange = { draft = draft.copy(baseUrl = it) },
                label = { Text("Frigate URL") },
                placeholder = { Text("http://192.168.1.50:5000 or https://host:8971") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.rtspBaseUrl,
                onValueChange = { draft = draft.copy(rtspBaseUrl = it) },
                label = { Text("RTSP Base URL (optional — leave blank for MSE)") },
                placeholder = { Text("rtsp://192.168.1.50:8554") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = draft.username, onValueChange = { draft = draft.copy(username = it) }, label = { Text("User (opt)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = draft.password, onValueChange = { draft = draft.copy(password = it) }, label = { Text("Pass (opt)") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            OutlinedTextField(
                value = outdoorCsv,
                onValueChange = { outdoorCsv = it },
                label = { Text("Outdoor Cameras (optional comma-separated IDs)") },
                placeholder = { Text("Auto-detected from Frigate 'Outside' group if blank") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SettingSwitch("Monitor this instance for alerts", null, draft.notificationsEnabled) {
                draft = draft.copy(notificationsEnabled = it)
            }

            // Optional Home Assistant integration toggle
            TextButton(onClick = { showHaFields = !showHaFields }) {
                Icon(if (showHaFields) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = AccentCyan)
                Spacer(Modifier.width(4.dp))
                Text(if (showHaFields) "Hide Home Assistant Settings" else "Connect Home Assistant (Optional)", color = AccentCyan, fontSize = 12.sp)
            }

            if (showHaFields) {
                OutlinedTextField(
                    value = draft.haUrl,
                    onValueChange = { draft = draft.copy(haUrl = it) },
                    label = { Text("Home Assistant URL") },
                    placeholder = { Text("http://192.168.1.50:8123") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.haToken,
                    onValueChange = { draft = draft.copy(haToken = it) },
                    label = { Text("Home Assistant Long-Lived Token") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.alarmsEntity,
                    onValueChange = { draft = draft.copy(alarmsEntity = it) },
                    label = { Text("Alarms / Sirens Entity (e.g. input_boolean.all_sirens)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.floodlightsEntity,
                    onValueChange = { draft = draft.copy(floodlightsEntity = it) },
                    label = { Text("Outdoor Floodlights Entity (e.g. input_boolean.outdoor_floodlights)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.indoorLightsEntity,
                    onValueChange = { draft = draft.copy(indoorLightsEntity = it) },
                    label = { Text("Indoor Lights Entity (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.lockEntity,
                    onValueChange = { draft = draft.copy(lockEntity = it) },
                    label = { Text("Door Lock Entity (e.g. lock.front_door, optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.alarmPanelEntity,
                    onValueChange = { draft = draft.copy(alarmPanelEntity = it) },
                    label = { Text("Alarm Panel Entity (e.g. alarm_control_panel.alarmo, optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.ttsScriptEntity,
                    onValueChange = { draft = draft.copy(ttsScriptEntity = it) },
                    label = { Text("Camera TTS Script (e.g. script.camera_tts, optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Button(
                onClick = {
                    val cams = outdoorCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    onSave(draft.copy(outdoorCameras = cams))
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save ${draft.name.ifBlank { "Instance" }}") }
        }
    }
}
