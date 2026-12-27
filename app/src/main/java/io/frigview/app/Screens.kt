package io.frigview.app

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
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

// Authentic shadcn/ui Dark Zinc palette
val BgDark = Color(0xFF09090B)        // --background (zinc-950)
val PanelDark = Color(0xFF0C0C0E)     // --card
val CardDark = Color(0xFF18181B)      // --secondary / --muted (zinc-900)
val ShadcnAccent = Color(0xFF27272A)  // --accent (zinc-800)
val AccentCyan = Color(0xFFFAFAFA)    // --primary (zinc-50 crisp white)
val PrimaryFg = Color(0xFF09090B)     // --primary-foreground (zinc-950)
val UniFiBlueSoft = Color(0xFFE4E4E7) // zinc-200
val UniFiHairline = Color(0xFF27272A) // --border / --input (zinc-800)
val UniFiGlass = Color(0xE609090B)    // dark zinc scrim
val LiveGreen = Color(0xFF10B981)     // emerald-500
val WarnAmber = Color(0xFFF59E0B)     // amber-500
val AlarmRed = Color(0xFFEF4444)      // destructive red-500
val DestructiveBg = Color(0xFF7F1D1D) // red-900 destructive surface
val TextBright = Color(0xFFFAFAFA)    // --foreground (zinc-50)
val TextMuted = Color(0xFFA1A1AA)     // --muted-foreground (zinc-400)

fun formatClock(epochSec: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochSec * 1000L))

fun formatDayClock(epochSec: Long): String =
    SimpleDateFormat("EEE dd MMM Â· HH:mm:ss", Locale.getDefault()).format(Date(epochSec * 1000L))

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
        if (active.hasAnyUrl() && activeOnline == false) {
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
                    text = "${active.name} unreachable â€” check LAN / WireGuard (auto-reconnecting)",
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
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PanelDark,
        border = BorderStroke(1.dp, UniFiHairline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 5.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            LazyRow(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(CardDark)
                    .border(1.dp, UniFiHairline, RoundedCornerShape(8.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(settings.sites, key = { it.id }) { site ->
                    val selected = settings.activeSiteId == site.id
                    val isUp = online[site.id] == true
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) AccentCyan else Color.Transparent)
                            .clickable { onSwitchSite(site.id) }
                            .padding(horizontal = 13.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (isUp) LiveGreen else Color(0xFF52525B))
                        )
                        Text(
                            text = site.name,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            color = if (selected) PrimaryFg else TextMuted,
                            maxLines = 1,
                        )
                    }
                }
            }

            val isNight = settings.securityMode == SecurityMode.NIGHT
            Surface(
                color = if (isNight) DestructiveBg else CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, if (isNight) AlarmRed.copy(alpha = 0.6f) else UniFiHairline),
                modifier = Modifier.clickable { onToggleMode() },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (isNight) Icons.Default.Nightlight else Icons.Default.WbSunny,
                        contentDescription = "Day/Night",
                        tint = if (isNight) TextBright else WarnAmber,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (isNight) "Night" else "Day",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextBright,
                    )
                }
            }

            Surface(
                color = CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.clickable { onCycleGrid() },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(Icons.Default.GridView, contentDescription = "Grid", tint = TextMuted, modifier = Modifier.size(14.dp))
                    Text("${settings.gridColumns}x", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = TextBright)
                }
            }

            Surface(
                color = CardDark,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.clickable { onRefresh() },
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Refresh",
                    tint = TextMuted,
                    modifier = Modifier.padding(7.dp).size(15.dp),
                )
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
    siteStats: Map<String, FrigateStats>,
    haState: Map<String, HaSecuritySnapshot>,
    online: Map<String, Boolean>,
    reconnectEpoch: Int,
    onSwitchSite: (String) -> Unit,
    onToggleMode: () -> Unit,
    onCycleGrid: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDetectTab: () -> Unit,
    onToggleFloodlights: (String) -> Unit,
    onToggleAlarms: (String) -> Unit,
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
            stats = siteStats[site.id],
            ha = haState[site.id] ?: HaSecuritySnapshot(),
            isOnline = online[site.id] == true,
            gridColumns = settings.gridColumns,
            autoBringToTop = settings.autoBringActiveToTop,
            reconnectEpoch = reconnectEpoch,
            onSwitchSite = onSwitchSite,
            onToggleMode = onToggleMode,
            onCycleGrid = onCycleGrid,
            onRefresh = onRefresh,
            onOpenSettings = onOpenSettings,
            onOpenDetectTab = onOpenDetectTab,
            onToggleFloodlights = { onToggleFloodlights(site.id) },
            onToggleAlarms = { onToggleAlarms(site.id) },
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
    stats: FrigateStats?,
    ha: HaSecuritySnapshot,
    isOnline: Boolean,
    gridColumns: Int,
    autoBringToTop: Boolean,
    reconnectEpoch: Int,
    onSwitchSite: (String) -> Unit,
    onToggleMode: () -> Unit,
    onCycleGrid: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDetectTab: () -> Unit,
    onToggleFloodlights: () -> Unit,
    onToggleAlarms: () -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onOpenScrub: (String, String, Long) -> Unit,
    onOpenFullScreen: (String, String) -> Unit,
) {
    var selectedGroup by remember(site.id) { mutableStateOf("All") }
    val allGroups = remember(cameras, settings.favoriteCameras) {
        val gs = linkedSetOf("All")
        if (settings.favoriteCameras.isNotEmpty()) gs.add("â˜… Favorites")
        if (cameras.any { it.isOutdoor }) gs.add("Outdoor")
        cameras.forEach { c -> c.groups.forEach { gs.add(it) } }
        gs.toList()
    }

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

    val detMs = stats?.detectorInferenceMs?.values?.firstOrNull()
    val statusBadge = buildString {
        append("${cameras.size} Online")
        if (detMs != null) append(String.format(Locale.US, " · %.1fms", detMs))
        if (FrigateApi.isUsingExternalProxy(site)) append(" · Proxy")
        if (site.clientCertPath.isNotBlank()) append(" · mTLS")
    }
    val isNight = settings.securityMode == SecurityMode.NIGHT

    Column(modifier = Modifier.fillMaxSize().background(BgDark)) {
        // 1. Passive Read-Only Top Status Strip (ZERO buttons at top — all controls live at the bottom!)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (isOnline) LiveGreen else TextMuted))
                Text(site.name, color = TextBright, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Text(statusBadge, color = UniFiBlueSoft, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
        }

        // 2. Hero Active Camera + Seamless Grid
        if (selectedGroup == "â˜… Favorites" && favoriteEntries.isNotEmpty()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridColumns),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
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
        } else if (!site.hasAnyUrl()) {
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
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = PrimaryFg),
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Configure Frigate", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Connecting to ${site.name}â€¦", color = TextBright, fontSize = 15.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(site.baseUrl, color = TextMuted, fontSize = 12.sp)
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridColumns),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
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

        // 3. Compact Group Pills
        if (allGroups.size > 1) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(allGroups) { grp ->
                    val sel = selectedGroup == grp
                    Surface(
                        color = if (sel) AccentCyan else PanelDark,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, if (sel) AccentCyan else UniFiHairline),
                        modifier = Modifier.clickable { selectedGroup = grp },
                    ) {
                        Text(
                            text = grp.replace('_', ' '),
                            color = if (sel) PrimaryFg else TextMuted,
                            fontSize = 11.sp,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        // 4. Recent Detections Strip
        if (events.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("RECENT DETECTIONS", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                Text("ALL â†’", color = UniFiBlueSoft, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onOpenDetectTab() })
            }
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(events.take(15), key = { it.id }) { ev ->
                    val labelColor = when {
                        ev.label == "person" -> UniFiBlueSoft
                        ev.plate != null -> LiveGreen
                        ev.label in setOf("car", "truck", "motorcycle") -> WarnAmber
                        else -> TextBright
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CardDark),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, UniFiHairline),
                        modifier = Modifier
                            .width(108.dp)
                            .height(60.dp)
                            .clickable { onOpenScrub(site.id, ev.camera, ev.startTime.toLong() - 5) },
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            AsyncImage(
                                model = FrigateApi.thumbnailUrl(site, ev.id),
                                contentDescription = ev.label,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .fillMaxWidth()
                                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE0000000))))
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = ev.plate ?: ev.label.replaceFirstChar { it.uppercase() },
                                    color = labelColor,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(formatAgo(ev.startTime.toLong()).replace(" ago", ""), color = Color(0xCCFFFFFF), fontSize = 8.5.sp)
                            }
                        }
                    }
                }
            }
        }

        // 5. Quick Home Assistant Glass Pills
        if (site.haToken.isNotBlank() && (site.floodlightsEntity.isNotBlank() || site.alarmsEntity.isNotBlank())) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (site.floodlightsEntity.isNotBlank()) {
                    Surface(
                        color = if (ha.floodlightsOn) AccentCyan else PanelDark,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (ha.floodlightsOn) AccentCyan else UniFiHairline),
                        modifier = Modifier.weight(1f).clickable { onToggleFloodlights() },
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.LightMode, contentDescription = null, tint = if (ha.floodlightsOn) PrimaryFg else WarnAmber, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (ha.floodlightsOn) "Floodlights ON" else "Floodlights", color = if (ha.floodlightsOn) PrimaryFg else TextBright, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                if (site.alarmsEntity.isNotBlank()) {
                    Surface(
                        color = if (ha.alarmsOn) AlarmRed else PanelDark,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (ha.alarmsOn) AlarmRed else DestructiveBg),
                        modifier = Modifier.weight(1f).clickable { onToggleAlarms() },
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = if (ha.alarmsOn) Color.White else AlarmRed, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (ha.alarmsOn) "STOP SIREN" else "Siren Ready", color = if (ha.alarmsOn) Color.White else Color(0xFFFCA5A5), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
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
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(if (isMoving) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(if (isHero) 16f / 9f else 16f / 10f)
            .combinedClickable(onClick = onClick, onDoubleClick = onDoubleClick),
    ) {
        Box(Modifier.fillMaxSize()) {
            LiveCameraPlayer(
                site = site,
                streamName = camera.subStream,
                modifier = Modifier.fillMaxSize(),
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
            )

            Row(
                modifier = Modifier
                    .align(if (isHero) Alignment.TopStart else Alignment.BottomStart)
                    .padding(if (isHero) 7.dp else 5.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(UniFiGlass)
                    .border(1.dp, UniFiHairline, RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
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
                    text = camera.label,
                    color = TextBright,
                    fontSize = if (isHero) 11.sp else 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isMoving) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (isHero) 7.dp else 5.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (hasPerson) AlarmRed else AccentCyan)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = activeLabels.joinToString(" ").uppercase(),
                        color = if (hasPerson) Color.White else PrimaryFg,
                        fontWeight = FontWeight.Bold,
                        fontSize = 8.5.sp,
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (isHero) 7.dp else 5.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(UniFiGlass)
                        .border(1.dp, UniFiHairline, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onToggleFavorite != null) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = "Favorite",
                            tint = if (isFavorite) WarnAmber else TextMuted,
                            modifier = Modifier.size(13.dp).clickable { onToggleFavorite() },
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = "Fullscreen",
                        tint = TextBright,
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val outdoorCams = remember(cameras) { cameras.filter { it.isOutdoor }.ifEmpty { cameras.take(6) } }
    val hasHa = site.hasHaConfigured()
    var talkingCamId by remember(site.id) { mutableStateOf<String?>(null) }
    val talkSession = remember(site.id) { TwoWayTalkSession() }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    DisposableEffect(talkSession) { onDispose { talkSession.stop() } }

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
                    val isTalkingHere = talkingCamId == cam.id
                    Box(Modifier.fillMaxWidth()) {
                        CameraLiveCard(
                            site = site,
                            camera = cam,
                            activeLabels = motion[cam.id].orEmpty(),
                            reconnectEpoch = reconnectEpoch,
                            onClick = { onOpenScrub(cam.id, System.currentTimeMillis() / 1000L - 45) },
                            onDoubleClick = { onOpenFullScreen(cam.id) },
                        )
                        Row(
                            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                color = if (isTalkingHere) AlarmRed else Color(0xD918181B),
                                shape = CircleShape,
                                border = BorderStroke(1.dp, if (isTalkingHere) AlarmRed else UniFiHairline),
                                modifier = Modifier.size(40.dp).clickable {
                                    if (isTalkingHere) {
                                        talkSession.stop(); talkingCamId = null
                                    } else {
                                        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                        if (hasPerm) {
                                            talkSession.stop()
                                            talkingCamId = cam.id
                                            talkSession.start(scope, site, cam, onStatus = {}, onEnded = { talkingCamId = null })
                                        } else {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isTalkingHere) Icons.Default.Mic else Icons.Default.Campaign,
                                        contentDescription = "Intercom Talk",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            if (hasHa && site.lockEntity.isNotBlank()) {
                                val unlocked = haState.lockLocked == false
                                Surface(
                                    color = if (unlocked) LiveGreen else Color(0xD918181B),
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, if (unlocked) LiveGreen else UniFiHairline),
                                    modifier = Modifier.size(40.dp).clickable { onToggleLock() },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (unlocked) Icons.Default.LockOpen else Icons.Default.Lock,
                                            contentDescription = "Door Lock",
                                            tint = Color.White,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // shadcn Access & Home Assistant Control Drawer
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelDark),
            shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
            border = BorderStroke(1.dp, if (haState.alarmsOn) AlarmRed else UniFiHairline),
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
                        Text(
                            text = if (haState.connected) {
                                if (HomeAssistantApi.isUsingHaCloud(site)) "HA Cloud" else "HA Connected"
                            } else "Connecting…",
                            color = if (haState.connected) LiveGreen else TextMuted,
                            fontSize = 11.sp,
                        )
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
                                    Text(if (haState.alarmsOn) "ALARMS ON â€” STOP" else "ALARMS OFF", fontWeight = FontWeight.Bold, fontSize = 12.sp)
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
                    SettingSwitch("Night Mode Only", "18:00â€“06:00 or when Night Mode is armed", prefs.nightModeOnly) { v -> onUpdateNotif { it.copy(nightModeOnly = v) } }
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
                        Text("Camera Order & Privacy Â· ${activeSite.name}", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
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
                            if (ap.label.isNotBlank()) Text("  â€”  ${ap.label}", color = TextBright)
                            Text(
                                text = if (ap.notifyOnMatch) " Â· Notify" else " Â· Quiet",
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
                                Text("$kind Â· $notifyTag", color = if (car.notifyOnMatch) WarnAmber else TextMuted, fontSize = 11.sp)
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
    val scope = rememberCoroutineScope()
    var draft by remember(site) { mutableStateOf(site) }
    var outdoorCsv by remember(site) { mutableStateOf(site.outdoorCameras.joinToString(", ")) }
    var showProxyAuth by remember(site.id) {
        mutableStateOf(
            site.externalUrl.isNotBlank() ||
                site.customHeaders.isNotEmpty() ||
                site.proxyBasicUser.isNotBlank() ||
                site.clientCertPath.isNotBlank()
        )
    }
    var showHaFields by remember(site.id) { mutableStateOf(site.haUrl.isNotBlank() || site.haExternalUrl.isNotBlank() || site.haToken.isNotBlank()) }
    var testStatus by remember(site.id) { mutableStateOf<String?>(null) }
    var haTestStatus by remember(site.id) { mutableStateOf<String?>(null) }
    var testing by remember(site.id) { mutableStateOf(false) }

    val certPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            SettingsRepository.importClientCert(uri, draft.id)
                .onSuccess { savedPath ->
                    draft = draft.copy(clientCertPath = savedPath)
                    testStatus = "Imported client certificate (.p12)"
                }
                .onFailure { testStatus = "Cert import failed: ${it.message}" }
        }
    }

    val certInspection = remember(draft.clientCertPath, draft.clientCertPassword) {
        if (draft.clientCertPath.isBlank()) null
        else NetworkClients.inspectClientCert(draft.clientCertPath, draft.clientCertPassword)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = PanelDark),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, UniFiHairline),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(draft.name.ifBlank { "Frigate Instance" }, color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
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
                label = { Text("Local / Primary Frigate URL") },
                placeholder = { Text("http://192.168.1.50:5000 or https://host/frigate") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.rtspBaseUrl,
                onValueChange = { draft = draft.copy(rtspBaseUrl = it) },
                label = { Text("LAN RTSP Base URL (optional — leave blank for MSE)") },
                placeholder = { Text("rtsp://192.168.1.50:8554") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = draft.username, onValueChange = { draft = draft.copy(username = it) }, label = { Text("Frigate User") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = draft.password, onValueChange = { draft = draft.copy(password = it) }, label = { Text("Frigate Pass") }, singleLine = true, modifier = Modifier.weight(1f))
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

            // Reverse Proxy, Custom Headers (Pangolin / Cloudflare Access / Immich-style) & mTLS
            HorizontalDivider(color = UniFiHairline)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(7.dp))
                    .background(CardDark)
                    .border(1.dp, UniFiHairline, RoundedCornerShape(7.dp))
                    .clickable { showProxyAuth = !showProxyAuth }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.VpnKey, contentDescription = null, tint = LiveGreen, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text("Reverse Proxy, Custom Headers & mTLS", color = TextBright, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    val summary = buildList {
                        if (draft.externalUrl.isNotBlank()) add("External URL")
                        if (draft.customHeaders.isNotEmpty()) add("${draft.customHeaders.size} header(s)")
                        if (draft.proxyBasicUser.isNotBlank()) add("Basic Auth")
                        if (draft.clientCertPath.isNotBlank()) add("mTLS .p12")
                    }.joinToString(" · ").ifBlank { "Pangolin · Cloudflare Access · Nginx / Caddy / Traefik" }
                    Text(summary, color = TextMuted, fontSize = 10.5.sp)
                }
                Icon(if (showProxyAuth) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = TextMuted)
            }

            if (showProxyAuth) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgDark)
                        .border(1.dp, UniFiHairline, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = draft.externalUrl,
                        onValueChange = { draft = draft.copy(externalUrl = it) },
                        label = { Text("External / Reverse Proxy URL (auto-failover off LAN)") },
                        placeholder = { Text("https://frigate.yourdomain.com or .../frigate") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text("Custom HTTP Headers (sent on API, MSE, VOD & Thumbnails)", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)

                    // 1-tap Presets: Pangolin, Cloudflare Access, API Key, Blank Header
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            UniFiFilterPill("+ Pangolin", false) {
                                val existingKeys = draft.customHeaders.map { it.key.lowercase() }.toSet()
                                val toAdd = buildList {
                                    if ("p-access-token-id" !in existingKeys) add(CustomHeader("P-Access-Token-Id", ""))
                                    if ("p-access-token" !in existingKeys) add(CustomHeader("P-Access-Token", ""))
                                }
                                if (toAdd.isNotEmpty()) draft = draft.copy(customHeaders = draft.customHeaders + toAdd)
                            }
                        }
                        item {
                            UniFiFilterPill("+ Cloudflare", false) {
                                val existingKeys = draft.customHeaders.map { it.key.lowercase() }.toSet()
                                val toAdd = buildList {
                                    if ("cf-access-client-id" !in existingKeys) add(CustomHeader("CF-Access-Client-Id", ""))
                                    if ("cf-access-client-secret" !in existingKeys) add(CustomHeader("CF-Access-Client-Secret", ""))
                                }
                                if (toAdd.isNotEmpty()) draft = draft.copy(customHeaders = draft.customHeaders + toAdd)
                            }
                        }
                        item {
                            UniFiFilterPill("+ API Key", false) {
                                draft = draft.copy(customHeaders = draft.customHeaders + CustomHeader("X-Api-Key", ""))
                            }
                        }
                        item {
                            UniFiFilterPill("+ Header", false) {
                                draft = draft.copy(customHeaders = draft.customHeaders + CustomHeader("", ""))
                            }
                        }
                    }

                    draft.customHeaders.forEachIndexed { idx, hdr ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = hdr.key,
                                onValueChange = { nextKey ->
                                    draft = draft.copy(customHeaders = draft.customHeaders.mapIndexed { i, h -> if (i == idx) h.copy(key = nextKey) else h })
                                },
                                label = { Text("Header", fontSize = 10.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(0.95f),
                            )
                            OutlinedTextField(
                                value = hdr.value,
                                onValueChange = { nextVal ->
                                    draft = draft.copy(customHeaders = draft.customHeaders.mapIndexed { i, h -> if (i == idx) h.copy(value = nextVal) else h })
                                },
                                label = { Text("Value", fontSize = 10.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1.15f),
                            )
                            IconButton(
                                onClick = { draft = draft.copy(customHeaders = draft.customHeaders.filterIndexed { i, _ -> i != idx }) },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Remove header", tint = AlarmRed, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    HorizontalDivider(color = UniFiHairline)
                    Text("Reverse Proxy Basic Auth (optional)", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = draft.proxyBasicUser,
                            onValueChange = { draft = draft.copy(proxyBasicUser = it) },
                            label = { Text("Proxy User") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = draft.proxyBasicPass,
                            onValueChange = { draft = draft.copy(proxyBasicPass = it) },
                            label = { Text("Proxy Pass") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    HorizontalDivider(color = UniFiHairline)
                    Text("mTLS Client Certificate (PKCS#12 .p12 / .pfx)", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { certPicker.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*")) },
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(1.dp, UniFiHairline),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = CardDark, contentColor = TextBright),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (draft.clientCertPath.isBlank()) "Import .p12 / .pfx Cert" else "Replace Client Cert", fontSize = 11.5.sp)
                        }
                        if (draft.clientCertPath.isNotBlank()) {
                            TextButton(onClick = { draft = draft.copy(clientCertPath = "", clientCertPassword = "") }) {
                                Text("Remove", color = AlarmRed, fontSize = 11.sp)
                            }
                        }
                    }
                    if (draft.clientCertPath.isNotBlank()) {
                        OutlinedTextField(
                            value = draft.clientCertPassword,
                            onValueChange = { draft = draft.copy(clientCertPassword = it) },
                            label = { Text("Certificate Passphrase (if encrypted)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        certInspection?.let { res ->
                            Text(
                                text = res.getOrElse { "✗ ${it.message ?: "Invalid cert or passphrase"}" },
                                color = if (res.isSuccess) LiveGreen else AlarmRed,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    SettingSwitch(
                        title = "Allow Self-Signed TLS Certificates",
                        subtitle = "Turn OFF to enforce strict public CA verification",
                        checked = draft.allowSelfSignedTls,
                        onCheckedChange = { draft = draft.copy(allowSelfSignedTls = it) },
                    )
                }
            }

            // Optional Home Assistant integration toggle
            TextButton(onClick = { showHaFields = !showHaFields }) {
                Icon(if (showHaFields) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = TextBright)
                Spacer(Modifier.width(4.dp))
                Text(if (showHaFields) "Hide Home Assistant Settings" else "Connect Home Assistant (Optional)", color = TextBright, fontSize = 12.sp)
            }

            if (showHaFields) {
                OutlinedTextField(
                    value = draft.haUrl,
                    onValueChange = { draft = draft.copy(haUrl = it) },
                    label = { Text("Local Home Assistant URL (optional if using HA Cloud)") },
                    placeholder = { Text("http://192.168.1.50:8123") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.haExternalUrl,
                    onValueChange = { draft = draft.copy(haExternalUrl = it) },
                    label = { Text("Home Assistant Cloud (Nabu Casa) / External URL") },
                    placeholder = { Text("https://xxxxxxxx.ui.nabu.casa") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.haToken,
                    onValueChange = { draft = draft.copy(haToken = it) },
                    label = { Text("Home Assistant Long-Lived Access Token") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                haTestStatus = "Testing Home Assistant…"
                                val res = HomeAssistantApi.testHaConnection(draft)
                                haTestStatus = res.getOrElse { "HA Failed: ${it.message}" }
                            }
                        },
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, UniFiHairline),
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = CardDark, contentColor = TextBright),
                    ) { Text("Test HA / Cloud", fontSize = 11.sp) }
                    UniFiFilterPill("+ HA Header", false) {
                        draft = draft.copy(haCustomHeaders = draft.haCustomHeaders + CustomHeader("", ""))
                    }
                }
                haTestStatus?.let { msg ->
                    Text(
                        text = msg,
                        color = if (msg.startsWith("Connected")) LiveGreen else WarnAmber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                draft.haCustomHeaders.forEachIndexed { idx, hdr ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = hdr.key,
                            onValueChange = { nk -> draft = draft.copy(haCustomHeaders = draft.haCustomHeaders.mapIndexed { i, h -> if (i == idx) h.copy(key = nk) else h }) },
                            label = { Text("HA Header", fontSize = 10.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(0.95f),
                        )
                        OutlinedTextField(
                            value = hdr.value,
                            onValueChange = { nv -> draft = draft.copy(haCustomHeaders = draft.haCustomHeaders.mapIndexed { i, h -> if (i == idx) h.copy(value = nv) else h }) },
                            label = { Text("Value", fontSize = 10.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1.15f),
                        )
                        IconButton(
                            onClick = { draft = draft.copy(haCustomHeaders = draft.haCustomHeaders.filterIndexed { i, _ -> i != idx }) },
                            modifier = Modifier.size(30.dp),
                        ) { Icon(Icons.Default.Close, contentDescription = "Remove", tint = AlarmRed, modifier = Modifier.size(16.dp)) }
                    }
                }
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

            testStatus?.let { msg ->
                Text(
                    text = msg,
                    color = if (msg.startsWith("Connected") || msg.startsWith("Imported")) LiveGreen else WarnAmber,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val cleanedHeaders = draft.customHeaders.filter { it.key.isNotBlank() }
                        val candidate = draft.copy(customHeaders = cleanedHeaders)
                        scope.launch {
                            testing = true
                            testStatus = "Testing connection…"
                            val res = FrigateApi.testConnection(candidate)
                            testStatus = res.getOrElse { "Failed: ${it.message}" }
                            testing = false
                        }
                    },
                    enabled = !testing,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = CardDark, contentColor = TextBright),
                    modifier = Modifier.weight(0.85f),
                ) { Text(if (testing) "Testing…" else "Test", fontWeight = FontWeight.Medium) }

                Button(
                    onClick = {
                        val cams = outdoorCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        val cleanedHeaders = draft.customHeaders.filter { it.key.isNotBlank() }
                        val cleanedHaHeaders = draft.haCustomHeaders.filter { it.key.isNotBlank() }
                        onSave(draft.copy(outdoorCameras = cams, customHeaders = cleanedHeaders, haCustomHeaders = cleanedHaHeaders))
                    },
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = PrimaryFg),
                    modifier = Modifier.weight(1.15f),
                ) { Text("Save ${draft.name.ifBlank { "Instance" }}", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}
