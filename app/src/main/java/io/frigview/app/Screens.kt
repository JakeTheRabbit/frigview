package io.frigview.app

import android.content.res.Configuration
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalConfiguration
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

val BgDark = Color(0xFF090B0E)
val PanelDark = Color(0xFF0F131A)
val CardDark = Color(0xFF141822)
val AccentCyan = Color(0xFF006FFF)
val UniFiBlueSoft = Color(0xFF3898FF)
val UniFiHairline = Color(0x18FFFFFF)
val UniFiGlass = Color(0xB80C0F14)
val LiveGreen = Color(0xFF22C55E)
val WarnAmber = Color(0xFFF59E0B)
val AlarmRed = Color(0xFFEF4444)
val TextBright = Color(0xFFF1F5F9)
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
    onToggleFavorite: (String, String) -> Unit,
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
            settings = settings,
            site = site,
            allCameras = cameras,
            cameras = cameras[site.id].orEmpty(),
            events = events[site.id].orEmpty(),
            motion = activeMotion[site.id].orEmpty(),
            allMotion = activeMotion,
            gridColumns = settings.gridColumns,
            autoBringToTop = settings.autoBringActiveToTop,
            reconnectEpoch = reconnectEpoch,
            onOpenSettings = onOpenSettings,
            onToggleFavorite = onToggleFavorite,
            onOpenScrub = onOpenScrub,
            onOpenFullScreen = onOpenFullScreen,
        )
    }
}

@Composable
private fun LiveWallPage(
    settings: AppSettings,
    site: SiteConfig,
    allCameras: Map<String, List<CameraInfo>>,
    cameras: List<CameraInfo>,
    events: List<FrigateEvent>,
    motion: Map<String, List<String>>,
    allMotion: Map<String, Map<String, List<String>>>,
    gridColumns: Int,
    autoBringToTop: Boolean,
    reconnectEpoch: Int,
    onOpenSettings: () -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onOpenScrub: (String, String, Long) -> Unit,
    onOpenFullScreen: (String, String) -> Unit,
) {
    var selectedGroup by remember(site.id) { mutableStateOf("All") }
    val allGroups = remember(cameras, settings.favoriteCameras) {
        val gs = linkedSetOf("All")
        if (settings.favoriteCameras.isNotEmpty()) gs.add("★ Favorites")
        if (cameras.any { it.isOutdoor }) gs.add("Outdoor")
        cameras.forEach { c -> c.groups.forEach { gs.add(it) } }
        gs.toList()
    }

    // Combined multi-site favorites list when "★ Favorites" is selected
    val favoriteEntries = remember(settings.favoriteCameras, allCameras, settings.sites) {
        settings.favoriteCameras.mapNotNull { key ->
            val parts = key.split(":", limit = 2)
            if (parts.size != 2) return@mapNotNull null
            val s = settings.siteById(parts[0]) ?: return@mapNotNull null
            val cam = allCameras[s.id]?.firstOrNull { it.id == parts[1] } ?: return@mapNotNull null
            s to cam
        }
    }

    val filtered = remember(cameras, selectedGroup, motion, autoBringToTop, settings.customCameraOrder[site.id]) {
        val customOrder = settings.customCameraOrder[site.id].orEmpty()
        val ordered = if (customOrder.isEmpty()) cameras else {
            val idxMap = customOrder.withIndex().associate { it.value to it.index }
            cameras.sortedBy { idxMap[it.id] ?: 999 }
        }
        val base = when (selectedGroup) {
            "All" -> ordered
            "Outdoor" -> ordered.filter { it.isOutdoor }.ifEmpty { ordered }
            else -> ordered.filter { selectedGroup in it.groups }
        }
        if (autoBringToTop && motion.isNotEmpty()) {
            base.sortedByDescending { if (motion[it.id].orEmpty().isNotEmpty()) 1 else 0 }
        } else base
    }

    Column(modifier = Modifier.fillMaxSize().background(BgDark)) {
        if (selectedGroup == "★ Favorites" && favoriteEntries.isNotEmpty()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridColumns),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                items(favoriteEntries, key = { "fav:${it.first.id}:${it.second.id}" }) { (favSite, cam) ->
                    CameraLiveCard(
                        site = favSite,
                        camera = cam,
                        activeLabels = allMotion[favSite.id]?.get(cam.id).orEmpty(),
                        reconnectEpoch = reconnectEpoch,
                        isFavorite = true,
                        onToggleFavorite = { onToggleFavorite(favSite.id, cam.id) },
                        onClick = { onOpenScrub(favSite.id, cam.id, System.currentTimeMillis() / 1000L - 45) },
                        onDoubleClick = { onOpenFullScreen(favSite.id, cam.id) },
                    )
                }
            }
        } else if (site.baseUrl.isBlank()) {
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
                contentPadding = PaddingValues(6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                // UniFi Protect-style Hero Active Camera spanning full width at top
                if (gridColumns > 1 && filtered.size >= 3) {
                    val hero = filtered.first()
                    val heroFavKey = "${site.id}:${hero.id}"
                    item(key = "hero:${site.id}:${hero.id}", span = { GridItemSpan(gridColumns) }) {
                        CameraLiveCard(
                            site = site,
                            camera = hero,
                            activeLabels = motion[hero.id].orEmpty(),
                            reconnectEpoch = reconnectEpoch,
                            isFavorite = heroFavKey in settings.favoriteCameras,
                            isHero = true,
                            onToggleFavorite = { onToggleFavorite(site.id, hero.id) },
                            onClick = { onOpenScrub(site.id, hero.id, System.currentTimeMillis() / 1000L - 45) },
                            onDoubleClick = { onOpenFullScreen(site.id, hero.id) },
                        )
                    }
                    items(filtered.drop(1), key = { "${site.id}:${it.id}" }) { cam ->
                        val favKey = "${site.id}:${cam.id}"
                        CameraLiveCard(
                            site = site,
                            camera = cam,
                            activeLabels = motion[cam.id].orEmpty(),
                            reconnectEpoch = reconnectEpoch,
                            isFavorite = favKey in settings.favoriteCameras,
                            onToggleFavorite = { onToggleFavorite(site.id, cam.id) },
                            onClick = { onOpenScrub(site.id, cam.id, System.currentTimeMillis() / 1000L - 45) },
                            onDoubleClick = { onOpenFullScreen(site.id, cam.id) },
                        )
                    }
                } else {
                    items(filtered, key = { "${site.id}:${it.id}" }) { cam ->
                        val favKey = "${site.id}:${cam.id}"
                        CameraLiveCard(
                            site = site,
                            camera = cam,
                            activeLabels = motion[cam.id].orEmpty(),
                            reconnectEpoch = reconnectEpoch,
                            isFavorite = favKey in settings.favoriteCameras,
                            onToggleFavorite = { onToggleFavorite(site.id, cam.id) },
                            onClick = { onOpenScrub(site.id, cam.id, System.currentTimeMillis() / 1000L - 45) },
                            onDoubleClick = { onOpenFullScreen(site.id, cam.id) },
                        )
                    }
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
                            .clickable { onOpenScrub(site.id, ev.camera, ev.startTime.toLong() - 5) },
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
    isFavorite: Boolean = false,
    isHero: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
) {
    val isMoving = activeLabels.isNotEmpty()
    val hasPerson = "person" in activeLabels
    val borderColor = when {
        hasPerson -> AlarmRed
        isMoving -> AccentCyan
        else -> UniFiHairline
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color.Black),
        shape = RoundedCornerShape(if (isHero) 14.dp else 10.dp),
        border = BorderStroke(if (isMoving) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(if (isHero) 16f / 9f else 16f / 10f)
            .combinedClickable(onClick = onClick, onDoubleClick = onDoubleClick),
    ) {
        // Zero-chrome edge-to-edge video with floating UniFi frosted-glass pills
        Box(Modifier.fillMaxSize()) {
            LiveCameraPlayer(
                site = site,
                streamName = if (isHero) camera.mainStream else camera.subStream,
                modifier = Modifier.fillMaxSize(),
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
            )

            // Subtle floating label pill (bottom-left on grid tiles, top-left on hero)
            Row(
                modifier = Modifier
                    .align(if (isHero) Alignment.TopStart else Alignment.BottomStart)
                    .padding(if (isHero) 8.dp else 5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(UniFiGlass)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (hasPerson) AlarmRed else if (isMoving) WarnAmber else LiveGreen)
                )
                Text(
                    text = if (isHero) "${camera.label} · HD" else camera.label,
                    color = Color.White,
                    fontSize = if (isHero) 11.sp else 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Active status badge or Favorite/Fullscreen floating controls
            if (isMoving) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (isHero) 8.dp else 5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (hasPerson) AlarmRed else AccentCyan)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = activeLabels.joinToString(" ").uppercase(),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 8.5.sp,
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (isHero) 8.dp else 5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(UniFiGlass)
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onToggleFavorite != null) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = "Favorite",
                            tint = if (isFavorite) WarnAmber else Color(0xCCFFFFFF),
                            modifier = Modifier.size(13.dp).clickable { onToggleFavorite() },
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = "Fullscreen",
                        tint = UniFiBlueSoft,
                        modifier = Modifier.size(14.dp).clickable { onDoubleClick() },
                    )
                }
            }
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
    cameras: Map<String, List<CameraInfo>>,
    onScrub: (String, String, Long) -> Unit,
    onMarkKnownAlert: (PendingAlert, String, String?, Boolean) -> Unit,
    onMarkKnownEvent: (FrigateEvent, String, String?, Boolean) -> Unit,
    onToggleRetain: (FrigateEvent, (Boolean) -> Unit) -> Unit,
    onDeleteEvent: (FrigateEvent, (Boolean) -> Unit) -> Unit,
    onSnooze: (Int) -> Unit,
    onDismiss: (String) -> Unit,
    onDismissAll: () -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSearch by remember { mutableStateOf(false) }
    var filterSiteId by remember { mutableStateOf<String?>(null) }

    // Event Search state
    var searchText by remember { mutableStateOf("") }
    var searchLabel by remember { mutableStateOf<String?>(null) }
    var searchDays by remember { mutableIntStateOf(7) }
    var searchExportAudio by remember { mutableStateOf(true) }
    var searchResults by remember { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    var searchLoading by remember { mutableStateOf(false) }

    // Mark Known dialog target (either an alert or a search event)
    var knownAlertTarget by remember { mutableStateOf<PendingAlert?>(null) }
    var knownEventTarget by remember { mutableStateOf<FrigateEvent?>(null) }

    val activeSite = filterSiteId?.let { settings.siteById(it) } ?: settings.activeSite()

    fun runSearch() {
        scope.launch {
            searchLoading = true
            val after = System.currentTimeMillis() / 1000L - searchDays * 86_400L
            val labels = searchLabel?.let { listOf(it) } ?: emptyList()
            val raw = FrigateApi.searchEvents(
                site = activeSite,
                labels = labels,
                afterSec = after,
                limit = 80,
            )
            val q = searchText.trim().lowercase()
            searchResults = if (q.isBlank()) raw else raw.filter { ev ->
                ev.camera.lowercase().contains(q) ||
                    ev.label.lowercase().contains(q) ||
                    (ev.subLabel?.lowercase()?.contains(q) == true) ||
                    (ev.plate?.lowercase()?.contains(q) == true) ||
                    (ev.description?.lowercase()?.contains(q) == true) ||
                    ev.zones.any { it.lowercase().contains(q) }
            }
            searchLoading = false
        }
    }

    LaunchedEffect(showSearch, activeSite.id, searchLabel, searchDays) {
        if (showSearch) runSearch()
    }

    val alerts = remember(settings.pendingAlerts, filterSiteId) {
        if (filterSiteId == null) settings.pendingAlerts
        else settings.pendingAlerts.filter { it.siteId == filterSiteId }
    }

    val nowSec = System.currentTimeMillis() / 1000L
    val snoozeRemainingMin = ((settings.notifPrefs.snoozeUntilEpochSec - nowSec) / 60L).coerceAtLeast(0L)

    Column(Modifier.fillMaxSize().background(BgDark)) {
        // Main scrollable list (Alerts or Event Search)
        if (!showSearch) {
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
                        val alertSite = SettingsRepository.siteConfig(alert.siteId)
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
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    item {
                                        Button(
                                            onClick = { onScrub(alert.siteId, alert.camera, alert.timestampSec - 5) },
                                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = BgDark),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                        ) { Text("Scrub", fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                                    }
                                    item {
                                        FilledTonalButton(
                                            onClick = {
                                                val s = (alert.timestampSec - 5).coerceAtLeast(0L)
                                                val e = (alert.endTimeSec ?: (alert.timestampSec + 25)) + 5
                                                scope.launch {
                                                    onToast("Exporting event clip…")
                                                    val r = MediaSaver.saveClipToGallery(context, alertSite, alert.camera, s, e, searchExportAudio)
                                                    onToast(if (r.isSuccess) "Saved event MP4 to Movies/FrigView" else "Event export failed")
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("Export", fontSize = 11.sp)
                                        }
                                    }
                                    item {
                                        OutlinedButton(
                                            onClick = { knownAlertTarget = alert },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                        ) {
                                            Icon(Icons.Default.Label, contentDescription = null, tint = LiveGreen, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("Mark Known", color = TextBright, fontSize = 11.sp)
                                        }
                                    }
                                    item {
                                        TextButton(onClick = { onDismiss(alert.id) }) { Text("Dismiss", color = AlarmRed, fontSize = 11.sp) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Event Search & History Mode
            Column(Modifier.fillMaxWidth().weight(1f)) {
                if (searchLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = AccentCyan, trackColor = CardDark)
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(searchResults, key = { "${it.siteId}:${it.id}" }) { ev ->
                        val evSite = SettingsRepository.siteConfig(ev.siteId)
                        val durSec = ((ev.endTime ?: (ev.startTime + 15.0)) - ev.startTime).toLong().coerceAtLeast(3L)
                        Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(10.dp)) {
                            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AsyncImage(
                                        model = FrigateApi.thumbnailUrl(evSite, ev.id),
                                        contentDescription = ev.label,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(84.dp, 54.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        val titleText = buildString {
                                            append(ev.label.uppercase())
                                            if (!ev.subLabel.isNullOrBlank()) append(" · ${ev.subLabel}")
                                            if (!ev.plate.isNullOrBlank()) append(" (${ev.plate})")
                                        }
                                        Text(titleText, color = if (ev.label == "person") AlarmRed else WarnAmber, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        Text("${friendlyCameraName(ev.camera)} · ${durSec}s", color = TextBright, fontSize = 12.sp)
                                        Text(formatDayClock(ev.startTime.toLong()), color = TextMuted, fontSize = 10.sp)
                                    }
                                    IconButton(
                                        onClick = { onToggleRetain(ev) { if (it) runSearch() } },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (ev.retainIndefinitely) Icons.Default.Star else Icons.Default.StarBorder,
                                            contentDescription = "Retain",
                                            tint = if (ev.retainIndefinitely) WarnAmber else TextMuted,
                                        )
                                    }
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    item {
                                        FilledTonalButton(
                                            onClick = { onScrub(ev.siteId, ev.camera, ev.startTime.toLong() - 3) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) { Text("Scrub", fontSize = 10.sp) }
                                    }
                                    item {
                                        Button(
                                            onClick = {
                                                val s = (ev.startTime.toLong() - 2).coerceAtLeast(0L)
                                                val e = (ev.endTime?.toLong() ?: (ev.startTime.toLong() + 20)) + 2
                                                scope.launch {
                                                    val aud = if (searchExportAudio) "with audio" else "no audio"
                                                    onToast("Exporting ${ev.label} event ($aud)…")
                                                    val r = MediaSaver.saveClipToGallery(context, evSite, ev.camera, s, e, searchExportAudio)
                                                    onToast(if (r.isSuccess) "Saved event MP4 ($aud)" else "Export failed")
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = BgDark),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) { Text("Export", fontWeight = FontWeight.Bold, fontSize = 10.sp) }
                                    }
                                    item {
                                        FilledTonalButton(
                                            onClick = {
                                                val s = (ev.startTime.toLong() - 2).coerceAtLeast(0L)
                                                val e = (ev.endTime?.toLong() ?: (ev.startTime.toLong() + 20)) + 2
                                                scope.launch {
                                                    onToast("Preparing event to share…")
                                                    val r = MediaSaver.shareClip(context, evSite, ev.camera, s, e, searchExportAudio)
                                                    if (r.isFailure) onToast("Share failed")
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) { Text("Share", fontSize = 10.sp) }
                                    }
                                    item {
                                        OutlinedButton(
                                            onClick = { knownEventTarget = ev },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) { Text("Mark Known", color = LiveGreen, fontSize = 10.sp) }
                                    }
                                    item {
                                        TextButton(
                                            onClick = { onDeleteEvent(ev) { if (it) runSearch() } },
                                            contentPadding = PaddingValues(horizontal = 6.dp),
                                        ) { Text("Delete", color = AlarmRed, fontSize = 10.sp) }
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom-docked Search & Filter controls
                Column(
                    modifier = Modifier.fillMaxWidth().background(PanelDark).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = searchText,
                            onValueChange = { searchText = it },
                            placeholder = { Text("Filter plate, person, camera, zone…", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(onClick = { runSearch() }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                            Icon(Icons.Default.Search, contentDescription = "Search", modifier = Modifier.size(16.dp))
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(listOf(null to "All", "person" to "Person", "car" to "Car", "dog" to "Dog", "package" to "Package", "license_plate" to "Plate")) { (lbl, txt) ->
                            FilterChip(selected = searchLabel == lbl, onClick = { searchLabel = lbl }, label = { Text(txt, fontSize = 10.sp) })
                        }
                        items(listOf(1 to "24h", 7 to "7d", 30 to "30d")) { (d, txt) ->
                            FilterChip(selected = searchDays == d, onClick = { searchDays = d }, label = { Text(txt, fontSize = 10.sp) })
                        }
                        item {
                            FilterChip(
                                selected = searchExportAudio,
                                onClick = { searchExportAudio = !searchExportAudio },
                                label = { Text(if (searchExportAudio) "Export Audio: ON" else "Export: No Audio", fontSize = 10.sp) },
                            )
                        }
                    }
                }
            }
        }

        // One-Tap Snooze Bar (bottom thumb zone)
        LazyRow(
            modifier = Modifier.fillMaxWidth().background(PanelDark).padding(horizontal = 10.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (snoozeRemainingMin > 0L) {
                item {
                    AssistChip(
                        onClick = { onSnooze(0) },
                        leadingIcon = { Icon(Icons.Default.NotificationsOff, contentDescription = null, tint = WarnAmber, modifier = Modifier.size(14.dp)) },
                        label = { Text("Snoozed ${snoozeRemainingMin}m · Tap to Resume", fontSize = 11.sp, color = WarnAmber) },
                    )
                }
            } else {
                item { Text("Snooze:", color = TextMuted, fontSize = 11.sp) }
                items(listOf(15 to "15m", 60 to "1h", 240 to "4h")) { (m, txt) ->
                    AssistChip(onClick = { onSnooze(m) }, label = { Text(txt, fontSize = 11.sp, color = TextBright) })
                }
            }
        }

        // Bottom thumb bar: Alerts vs Search Events + Instance Filters + Dismiss All
        Row(
            modifier = Modifier.fillMaxWidth().background(PanelDark).padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = !showSearch,
                onClick = { showSearch = false },
                label = { Text("Alerts (${settings.pendingAlerts.size})", fontSize = 11.sp) },
            )
            FilterChip(
                selected = showSearch,
                onClick = { showSearch = true },
                label = { Text("Search Events", fontSize = 11.sp) },
            )
            LazyRow(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                item { FilterChip(selected = filterSiteId == null, onClick = { filterSiteId = null }, label = { Text("All", fontSize = 11.sp) }) }
                items(settings.sites, key = { it.id }) { s ->
                    FilterChip(selected = filterSiteId == s.id, onClick = { filterSiteId = s.id }, label = { Text(s.name, fontSize = 11.sp) })
                }
            }
            if (!showSearch && settings.pendingAlerts.isNotEmpty()) {
                TextButton(onClick = onDismissAll, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("Clear", color = AlarmRed, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                }
            }
        }
    }

    // Mark Known dialog for Alert
    knownAlertTarget?.let { a ->
        MarkKnownEntityDialog(
            title = if (a.isPerson) "Mark Person Known" else "Mark Vehicle Known",
            isPerson = a.isPerson,
            defaultLabel = a.plate ?: "",
            defaultPlate = a.plate,
            thumbModel = a.thumbPath?.takeIf { File(it).exists() }?.let(::File),
            onDismiss = { knownAlertTarget = null },
            onConfirm = { lbl, plate, notify ->
                onMarkKnownAlert(a, lbl, plate, notify)
                knownAlertTarget = null
            },
        )
    }

    // Mark Known dialog for Search Event
    knownEventTarget?.let { ev ->
        val evSite = SettingsRepository.siteConfig(ev.siteId)
        val isPerson = ev.label == "person"
        MarkKnownEntityDialog(
            title = if (isPerson) "Mark Person Known" else "Mark Vehicle Known",
            isPerson = isPerson,
            defaultLabel = ev.subLabel ?: ev.plate ?: "",
            defaultPlate = ev.plate,
            thumbModel = FrigateApi.thumbnailUrl(evSite, ev.id),
            onDismiss = { knownEventTarget = null },
            onConfirm = { lbl, plate, notify ->
                onMarkKnownEvent(ev, lbl, plate, notify)
                knownEventTarget = null
            },
        )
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
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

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

    // Multi-camera Synchronized Scrub state (up to 4 cameras on the exact same clock)
    var multiCamSync by remember { mutableStateOf(false) }
    val syncCameras = remember(cameras, target.camera, multiCamSync) {
        if (!multiCamSync) emptyList()
        else {
            val others = cameras.filter { it.id != target.camera && it.isOutdoor }.ifEmpty { cameras.filter { it.id != target.camera } }
            others.take(3).map { it.id }
        }
    }
    val extraSyncPlayers = remember(site.id, syncCameras, windowStart) {
        syncCameras.map { camId ->
            camId to buildVodPlayer(context, site, camId, windowStart, windowEnd, initialSeekMs).apply { volume = 0f }
        }
    }
    DisposableEffect(extraSyncPlayers) {
        onDispose { extraSyncPlayers.forEach { it.second.release() } }
    }

    var isPlaying by remember { mutableStateOf(true) }
    var speed by remember { mutableStateOf(1f) }
    var positionMs by remember { mutableStateOf(initialSeekMs) }
    var dragging by remember { mutableStateOf(false) }

    // Zoomable timeline state: index into SCRUB_ZOOM_SPANS_MS (0 = 1h .. 5 = 5s frame-level)
    var zoomIndex by remember { mutableIntStateOf(0) }
    var zoomCenterOffsetMs by remember { mutableStateOf(initialSeekMs) }

    // Frame-accurate export [IN .. OUT] in epoch milliseconds
    var exportStartMs by remember(site.id, target.camera) { mutableStateOf<Long?>(null) }
    var exportEndMs by remember(site.id, target.camera) { mutableStateOf<Long?>(null) }
    var exportIncludeAudio by remember { mutableStateOf(true) }

    fun seekAll(targetOffsetMs: Long) {
        val clamped = targetOffsetMs.coerceIn(0L, windowDurationSec * 1000L)
        positionMs = clamped
        vodPlayer.seekTo(clamped)
        extraSyncPlayers.forEach { it.second.seekTo(clamped) }
    }

    fun setAllPlaying(play: Boolean) {
        if (play) {
            vodPlayer.play()
            extraSyncPlayers.forEach { it.second.play() }
        } else {
            vodPlayer.pause()
            extraSyncPlayers.forEach { it.second.pause() }
        }
    }

    fun setAllSpeed(nextSpeed: Float) {
        speed = nextSpeed
        vodPlayer.playbackParameters = PlaybackParameters(nextSpeed)
        extraSyncPlayers.forEach { it.second.playbackParameters = PlaybackParameters(nextSpeed) }
    }

    LaunchedEffect(vodPlayer) {
        while (true) {
            if (!dragging) {
                positionMs = vodPlayer.currentPosition.coerceAtLeast(0L)
                isPlaying = vodPlayer.isPlaying
                if (zoomIndex == 0) zoomCenterOffsetMs = positionMs
            }
            delay(120)
        }
    }
    DisposableEffect(vodPlayer) { onDispose { vodPlayer.release() } }

    val currentEpochMs = windowStart * 1000L + positionMs
    val currentEpochSec = currentEpochMs / 1000L
    val activeCamInfo = cameras.firstOrNull { it.id == target.camera }
        ?: CameraInfo(target.camera, friendlyCameraName(target.camera), "${target.camera}_sub", target.camera, true)

    val viewSpanMs = SCRUB_ZOOM_SPANS_MS[zoomIndex].first
    val zoomLabel = SCRUB_ZOOM_SPANS_MS[zoomIndex].second
    val windowStartMs = windowStart * 1000L
    val windowEndMs = windowEnd * 1000L
    val viewStartMs = if (zoomIndex == 0) {
        windowStartMs
    } else {
        (windowStartMs + zoomCenterOffsetMs - viewSpanMs / 2L)
            .coerceIn(windowStartMs, (windowEndMs - viewSpanMs).coerceAtLeast(windowStartMs))
    }

    val scrubControls: @Composable ColumnScope.() -> Unit = {
        // 1. Zoomable Precision Timeline with draggable IN/OUT frame handles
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
                val offset = (epochMs - windowStartMs).coerceIn(0L, windowDurationSec * 1000L)
                seekAll(offset)
            },
            onDragStartHandleMs = { epochMs ->
                val clamped = epochMs.coerceIn(windowStartMs, windowEndMs)
                exportStartMs = clamped
                if (exportEndMs != null && exportEndMs!! <= clamped + 500L) {
                    exportEndMs = (clamped + 2000L).coerceAtMost(windowEndMs)
                }
            },
            onDragEndHandleMs = { epochMs ->
                val clamped = epochMs.coerceIn(windowStartMs, windowEndMs)
                exportEndMs = clamped
                if (exportStartMs != null && exportStartMs!! >= clamped - 500L) {
                    exportStartMs = (clamped - 2000L).coerceAtLeast(windowStartMs)
                }
            },
            onPinchZoom = { factor ->
                if (factor > 1.08f && zoomIndex < SCRUB_ZOOM_SPANS_MS.lastIndex) {
                    zoomCenterOffsetMs = positionMs
                    zoomIndex++
                } else if (factor < 0.92f && zoomIndex > 0) {
                    zoomCenterOffsetMs = positionMs
                    zoomIndex--
                }
            },
        )

        // 2. Zoom & Frame-Stepping Row: Zoom -, Zoom label, Zoom +, -1f, +1f, Slow-mo/Speed
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(
                    onClick = {
                        if (zoomIndex > 0) {
                            zoomCenterOffsetMs = positionMs
                            zoomIndex--
                        }
                    },
                    modifier = Modifier.size(28.dp),
                ) { Icon(Icons.Default.ZoomOut, contentDescription = "Zoom out timeline", modifier = Modifier.size(16.dp)) }
                Text(zoomLabel, color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                FilledTonalIconButton(
                    onClick = {
                        if (zoomIndex < SCRUB_ZOOM_SPANS_MS.lastIndex) {
                            zoomCenterOffsetMs = positionMs
                            zoomIndex++
                        }
                    },
                    modifier = Modifier.size(28.dp),
                ) { Icon(Icons.Default.ZoomIn, contentDescription = "Zoom in timeline", modifier = Modifier.size(16.dp)) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        setAllPlaying(false)
                        seekAll(positionMs - 66L)
                    },
                    contentPadding = PaddingValues(horizontal = 5.dp),
                    modifier = Modifier.height(28.dp),
                ) { Text("‹ 1f", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                TextButton(
                    onClick = {
                        setAllPlaying(false)
                        seekAll(positionMs + 66L)
                    },
                    contentPadding = PaddingValues(horizontal = 5.dp),
                    modifier = Modifier.height(28.dp),
                ) { Text("1f ›", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                TextButton(
                    onClick = {
                        val next = when (speed) {
                            0.25f -> 0.5f
                            0.5f -> 1f
                            1f -> 2f
                            2f -> 4f
                            else -> 0.25f
                        }
                        setAllSpeed(next)
                    },
                    contentPadding = PaddingValues(horizontal = 5.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    val spdTxt = if (speed < 1f) "${speed}x" else "${speed.toInt()}x"
                    Text(spdTxt, color = WarnAmber, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }

        // 3. Transport row: Prev Event, -10s, Play/Pause, +10s, Next Event, Multi-Cam Sync
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = {
                    val prev = windowEvents.lastOrNull { it.startTime.toLong() < currentEpochSec - 3 }
                    if (prev != null) seekAll(((prev.startTime.toLong() - 3 - windowStart).coerceAtLeast(0L)) * 1000L)
                    else onToast("No earlier event in this hour")
                },
                modifier = Modifier.size(32.dp),
            ) { Icon(Icons.Default.SkipPrevious, contentDescription = "Prev Event", tint = WarnAmber) }
            TextButton(onClick = { seekAll(positionMs - 10_000L) }, contentPadding = PaddingValues(horizontal = 5.dp)) {
                Text("-10s", color = TextBright, fontSize = 11.sp)
            }
            FilledIconButton(
                onClick = { setAllPlaying(!vodPlayer.isPlaying) },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentCyan, contentColor = BgDark),
                modifier = Modifier.size(36.dp),
            ) { Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play/Pause") }
            TextButton(onClick = { seekAll(positionMs + 10_000L) }, contentPadding = PaddingValues(horizontal = 5.dp)) {
                Text("+10s", color = TextBright, fontSize = 11.sp)
            }
            IconButton(
                onClick = {
                    val next = windowEvents.firstOrNull { it.startTime.toLong() > currentEpochSec + 3 }
                    if (next != null) seekAll(((next.startTime.toLong() - 3 - windowStart).coerceAtLeast(0L)) * 1000L)
                    else onToast("No later event in this hour")
                },
                modifier = Modifier.size(32.dp),
            ) { Icon(Icons.Default.SkipNext, contentDescription = "Next Event", tint = WarnAmber) }
            FilterChip(
                selected = multiCamSync,
                onClick = { multiCamSync = !multiCamSync },
                label = { Text("Sync", fontSize = 10.sp) },
                modifier = Modifier.height(28.dp),
            )
        }

        // 4. Quick Event Select pills ("Tap an event to select its exact range & export")
        if (windowEvents.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                items(windowEvents.take(12), key = { it.id }) { ev ->
                    val evStartMs = ((ev.startTime - 2.0) * 1000.0).toLong().coerceIn(windowStartMs, windowEndMs)
                    val evEndMs = (((ev.endTime ?: (ev.startTime + 15.0)) + 2.0) * 1000.0).toLong().coerceIn(evStartMs + 2000L, windowEndMs)
                    val selected = exportStartMs == evStartMs && exportEndMs == evEndMs
                    FilterChip(
                        selected = selected,
                        onClick = {
                            exportStartMs = evStartMs
                            exportEndMs = evEndMs
                            zoomCenterOffsetMs = evStartMs - windowStartMs
                            seekAll(evStartMs - windowStartMs)
                            onToast("Selected ${ev.label} event (${(evEndMs - evStartMs) / 1000}s) — tap Export or drag handles")
                        },
                        label = { Text("${ev.label} ${formatClock(ev.startTime.toLong())}", fontSize = 10.sp) },
                        modifier = Modifier.height(26.dp),
                    )
                }
            }
        }

        // 5. Start Here / Finish Here / Clear / Audio ON-OFF Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = {
                    exportStartMs = currentEpochMs
                    if (exportEndMs != null && exportEndMs!! <= currentEpochMs) {
                        exportEndMs = (currentEpochMs + 30_000L).coerceAtMost(windowEndMs)
                    }
                    onToast("Start set: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (exportStartMs != null) Color(0xFF14532D) else CardDark,
                    contentColor = if (exportStartMs != null) LiveGreen else TextBright,
                ),
            ) {
                Text(
                    text = exportStartMs?.let { "In ${formatPreciseTime(it, zoomIndex >= 4)}" } ?: "Start Here",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            FilledTonalButton(
                onClick = {
                    exportEndMs = currentEpochMs
                    if (exportStartMs != null && exportStartMs!! >= currentEpochMs) {
                        exportStartMs = (currentEpochMs - 30_000L).coerceAtLeast(windowStartMs)
                    }
                    onToast("Finish set: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (exportEndMs != null) Color(0xFF452B0F) else CardDark,
                    contentColor = if (exportEndMs != null) WarnAmber else TextBright,
                ),
            ) {
                Text(
                    text = exportEndMs?.let { "Out ${formatPreciseTime(it, zoomIndex >= 4)}" } ?: "Finish Here",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (exportStartMs != null || exportEndMs != null) {
                TextButton(
                    onClick = { exportStartMs = null; exportEndMs = null },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) { Text("Clear", color = TextMuted, fontSize = 10.sp) }
            }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(
                onClick = { exportIncludeAudio = !exportIncludeAudio },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (exportIncludeAudio) CardDark else Color(0xFF451A1E),
                    contentColor = if (exportIncludeAudio) LiveGreen else WarnAmber,
                ),
            ) {
                Text(if (exportIncludeAudio) "Audio: ON" else "No Audio", fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 6. Time jump & camera chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            item { AssistChip(onClick = { windowStart -= 3600L; zoomIndex = 0 }, label = { Text("← 1h", fontSize = 10.sp, color = TextBright) }) }
            item { AssistChip(onClick = { windowStart += 3600L; zoomIndex = 0 }, label = { Text("1h →", fontSize = 10.sp, color = TextBright) }) }
            items((0..6).toList()) { d ->
                val lbl = when (d) { 0 -> "Today"; 1 -> "Yesterday"; else -> "-${d}d" }
                AssistChip(onClick = { windowStart = (System.currentTimeMillis() / 1000L - d * 86_400L) - 3600L; zoomIndex = 0 }, label = { Text(lbl, fontSize = 10.sp, color = AccentCyan) })
            }
            items(cameras.filter { it.isOutdoor }.ifEmpty { cameras }) { c ->
                FilterChip(selected = c.id == target.camera, onClick = { onSelectCamera(c.id) }, label = { Text(c.label, fontSize = 10.sp) })
            }
        }

        // 7. Bottom Action Row: Back, HA Lights/Alarm, Fullscreen, Export, Share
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
                ) { Text(if (haState.floodlightsOn) "Lights ON" else "Lights", fontSize = 10.sp, fontWeight = FontWeight.Bold) }
            }
            if (site.haToken.isNotBlank() && site.alarmsEntity.isNotBlank()) {
                FilledTonalButton(
                    onClick = onToggleAlarms,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (haState.alarmsOn) AlarmRed else Color(0xFF451A1E),
                        contentColor = Color.White,
                    ),
                ) { Text(if (haState.alarmsOn) "STOP" else "Alarm", fontSize = 10.sp, fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { onOpenFullScreen(target.camera) }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Fullscreen, contentDescription = "Full screen", tint = AccentCyan, modifier = Modifier.size(20.dp))
            }
            IconButton(
                onClick = {
                    val s = (exportStartMs?.div(1000L)) ?: (currentEpochSec - 15)
                    val e = (exportEndMs?.div(1000L)) ?: (s + 60)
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
                    val s = (exportStartMs?.div(1000L)) ?: (currentEpochSec - 15)
                    val e = (exportEndMs?.div(1000L)) ?: (s + 60)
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

    val videoPane: @Composable BoxScope.() -> Unit = {
        if (multiCamSync && extraSyncPlayers.isNotEmpty()) {
            // 2x2 Synchronized Multi-Camera Scrub Grid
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
                                    color = AccentCyan,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(4.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xA60A0C10))
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxWidth().weight(0.55f).background(Color.Black)) {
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
                Box(modifier = Modifier.fillMaxWidth().weight(0.45f).background(Color.Black)) {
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
            }
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(BgDark)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Box(Modifier.weight(1f).fillMaxHeight(), content = videoPane)
            Column(
                modifier = Modifier
                    .width(300.dp)
                    .fillMaxHeight()
                    .background(PanelDark)
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.Bottom),
                content = scrubControls,
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(BgDark)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Box(Modifier.fillMaxWidth().weight(1f), content = videoPane)
            Column(
                modifier = Modifier.fillMaxWidth().background(PanelDark).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = scrubControls,
            )
        }
    }
}

@Composable
fun SettingsScreen(
    settings: AppSettings,
    cameras: Map<String, List<CameraInfo>>,
    siteStats: Map<String, FrigateStats>,
    onRefreshStats: (String) -> Unit,
    onAddSite: (String) -> Unit,
    onRemoveSite: (String) -> Unit,
    onSaveSite: (SiteConfig) -> Unit,
    onToggleAutoTop: () -> Unit,
    onToggleBiometric: (Boolean) -> Unit,
    onMoveCameraOrder: (String, String, Int) -> Unit,
    onTogglePrivacy: (String, String, String, Boolean) -> Unit,
    onImportConfig: (String) -> Unit,
    onUpdateNotif: ((NotificationPrefs) -> NotificationPrefs) -> Unit,
    onAddPlate: (String, String) -> Unit,
    onRemovePlate: (String) -> Unit,
    onCaptureParked: (String, String, String) -> Unit,
    onImportPhoto: (Uri, String) -> Unit,
    onRemoveCar: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    var newSiteName by remember { mutableStateOf("") }
    var plateInput by remember { mutableStateOf("") }
    var plateLabelInput by remember { mutableStateOf("") }
    var carLabelInput by remember { mutableStateOf("") }
    var ssidInput by remember { mutableStateOf("") }
    var showQrConfigDialog by remember { mutableStateOf(false) }

    val currentWifiSsid = remember { WifiSsidHelper.currentSsid(context) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onImportPhoto(uri, carLabelInput)
            carLabelInput = ""
        }
    }

    val prefs = settings.notifPrefs
    val activeSite = settings.activeSite()
    val activeCams = cameras[activeSite.id].orEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgDark),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 0. System Health & Storage Card
        item {
            FrigateHealthCard(
                siteName = activeSite.name,
                stats = siteStats[activeSite.id],
                onRefresh = { onRefreshStats(activeSite.id) },
            )
        }

        // 0b. Security, Biometric Lock & QR/JSON Config Backup
        item {
            Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("App Security & Backup", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    SettingSwitch(
                        title = "Biometric App Lock",
                        subtitle = "Require fingerprint, face, or PIN when opening FrigView",
                        checked = settings.biometricLockEnabled,
                        onCheckedChange = onToggleBiometric,
                    )
                    Button(
                        onClick = { showQrConfigDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = CardDark, contentColor = AccentCyan),
                    ) {
                        Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export / Import Config (QR Code & JSON)", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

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

        // 2. Smart Notifications, Wi-Fi Auto-Mode & Live Wall Behavior
        item {
            Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Live Wall, Wi-Fi Mode & Notifications", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    SettingSwitch("Auto-Bring Active Cameras to Top", "Float cameras with moving person/car to top of grid", settings.autoBringActiveToTop) { onToggleAutoTop() }
                    HorizontalDivider(color = CardDark)
                    SettingSwitch("Background Alert Monitor", "Polls enabled Frigate instances for security alerts", prefs.enabled) { v -> onUpdateNotif { it.copy(enabled = v) } }
                    SettingSwitch("Outdoor Cameras Only", "Ignore indoor motion", prefs.outdoorOnly) { v -> onUpdateNotif { it.copy(outdoorOnly = v) } }
                    SettingSwitch("Alert on People", null, prefs.peopleEnabled) { v -> onUpdateNotif { it.copy(peopleEnabled = v) } }
                    SettingSwitch("Alert on Unknown Vehicles", "Filters out known plates & parked cars", prefs.vehiclesEnabled) { v -> onUpdateNotif { it.copy(vehiclesEnabled = v) } }
                    SettingSwitch("Night Mode Only", "18:00–06:00 or when Night Mode is armed", prefs.nightModeOnly) { v -> onUpdateNotif { it.copy(nightModeOnly = v) } }
                    SettingSwitch("Gentle Notification Sound", null, prefs.gentleSound) { v -> onUpdateNotif { it.copy(gentleSound = v) } }
                    SettingSwitch("Vibrate", null, prefs.vibrate) { v -> onUpdateNotif { it.copy(vibrate = v) } }

                    HorizontalDivider(color = CardDark)
                    SettingSwitch(
                        title = "Auto-Mute on Trusted Wi-Fi",
                        subtitle = "Automatically silence alerts when connected to your trusted Wi-Fi SSIDs (zero GPS drain)",
                        checked = prefs.autoMuteOnTrustedWifi,
                        onCheckedChange = { v -> onUpdateNotif { it.copy(autoMuteOnTrustedWifi = v) } },
                    )
                    if (currentWifiSsid != null && currentWifiSsid !in prefs.trustedWifiSsids) {
                        OutlinedButton(
                            onClick = { onUpdateNotif { it.copy(trustedWifiSsids = (it.trustedWifiSsids + currentWifiSsid).distinct()) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("+ Add Current Wi-Fi: $currentWifiSsid", color = AccentCyan, fontSize = 12.sp) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = ssidInput,
                            onValueChange = { ssidInput = it },
                            label = { Text("Trusted Wi-Fi SSID") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(onClick = {
                            val s = ssidInput.trim()
                            if (s.isNotEmpty()) {
                                onUpdateNotif { it.copy(trustedWifiSsids = (it.trustedWifiSsids + s).distinct()) }
                                ssidInput = ""
                            }
                        }) { Text("Add") }
                    }
                    prefs.trustedWifiSsids.forEach { ssid ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Wifi, contentDescription = null, tint = LiveGreen, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(ssid, color = TextBright, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { onUpdateNotif { it.copy(trustedWifiSsids = it.trustedWifiSsids - ssid) } }) {
                                Text("Remove", color = AlarmRed, fontSize = 11.sp)
                            }
                        }
                    }

                    if (activeCams.isNotEmpty()) {
                        HorizontalDivider(color = CardDark)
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

        // 2b. Custom Camera Order & Per-Camera Privacy Toggles
        if (activeCams.isNotEmpty()) {
            item {
                val customOrder = settings.customCameraOrder[activeSite.id].orEmpty()
                val orderedCams = if (customOrder.isEmpty()) activeCams else {
                    val idxMap = customOrder.withIndex().associate { it.value to it.index }
                    activeCams.sortedBy { idxMap[it.id] ?: 999 }
                }
                Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Camera Order & Privacy · ${activeSite.name}", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Reorder cameras on the Live Wall or toggle Frigate Detect/Record/Snapshots.", color = TextMuted, fontSize = 11.sp)
                        orderedCams.forEach { cam ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CardDark).padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(cam.label, color = TextBright, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                IconButton(onClick = { onMoveCameraOrder(activeSite.id, cam.id, -1) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move up", tint = AccentCyan, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onMoveCameraOrder(activeSite.id, cam.id, 1) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move down", tint = AccentCyan, modifier = Modifier.size(18.dp))
                                }
                                TextButton(
                                    onClick = { onTogglePrivacy(activeSite.id, cam.id, "detect", false) },
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                ) { Text("Pause", color = WarnAmber, fontSize = 10.sp) }
                                TextButton(
                                    onClick = { onTogglePrivacy(activeSite.id, cam.id, "detect", true) },
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                ) { Text("Resume", color = LiveGreen, fontSize = 10.sp) }
                            }
                        }
                    }
                }
            }
        }

        // 3. Known Vehicles & People
        item {
            Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Known Vehicles & People", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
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
                            Text(
                                text = if (ap.notifyOnMatch) " · Notify" else " · Quiet",
                                color = if (ap.notifyOnMatch) WarnAmber else LiveGreen,
                                fontSize = 11.sp,
                            )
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
                                val kind = if (car.entityType == "person") "Person" else if (car.isParked) "Parked Vehicle" else "Vehicle"
                                val notifyTag = if (car.notifyOnMatch) "Notify: ON" else "Quiet"
                                Text("$kind · $notifyTag", color = if (car.notifyOnMatch) WarnAmber else TextMuted, fontSize = 11.sp)
                            }
                            TextButton(onClick = { onRemoveCar(car.id) }) { Text("Remove", color = AlarmRed, fontSize = 11.sp) }
                        }
                    }
                }
            }
        }
    }

    if (showQrConfigDialog) {
        ConfigExportImportDialog(
            onImportJson = onImportConfig,
            onToast = onToast,
            onDismiss = { showQrConfigDialog = false },
        )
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
