package io.frigview.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val FAVORITES = "Favorites"

fun formatClock(epochSec: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochSec * 1000L))

fun formatDayClock(epochSec: Long): String =
    SimpleDateFormat("EEE d MMM, HH:mm:ss", Locale.getDefault()).format(Date(epochSec * 1000L))

fun formatAgo(epochSec: Long): String {
    val diff = (System.currentTimeMillis() / 1000L - epochSec).coerceAtLeast(0)
    return when {
        diff < 60 -> "just now"
        diff < 3600 -> "${diff / 60} min ago"
        diff < 86400 -> "${diff / 3600} h ago"
        else -> "${diff / 86400} d ago"
    }
}

fun friendlyLabel(label: String): String = label.replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
fun AppHeader(
    title: String,
    settings: AppSettings,
    online: Map<String, Boolean>,
    onSwitchSite: (String) -> Unit,
    onToggleMode: () -> Unit,
) {
    val active = settings.activeSite()
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(BgDark).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.Shield, contentDescription = null, tint = TextBright, modifier = Modifier.size(21.dp))
            Text(title, color = TextBright, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (active.hasAnyUrl()) {
                Box {
                    HeaderPill(onClick = { if (settings.sites.size > 1) open = true }) {
                        Box(
                            Modifier.size(7.dp).clip(CircleShape).background(
                                when (online[active.id]) { true -> LiveGreen; false -> AlarmRed; null -> TextMuted }
                            )
                        )
                        Text(active.name, color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 110.dp))
                        if (settings.sites.size > 1) Icon(Icons.Outlined.ExpandMore, contentDescription = "Switch site", tint = TextMuted, modifier = Modifier.size(16.dp))
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = PanelDark) {
                        settings.sites.forEach { site ->
                            DropdownMenuItem(
                                text = { Text(site.name, color = TextBright, fontSize = 14.sp) },
                                leadingIcon = {
                                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (online[site.id] == true) LiveGreen else ShadcnAccent))
                                },
                                onClick = { open = false; onSwitchSite(site.id) },
                            )
                        }
                    }
                }
            }
            val night = settings.securityMode == SecurityMode.NIGHT
            HeaderPill(onClick = onToggleMode) {
                Icon(
                    if (night) Icons.Outlined.DarkMode else Icons.Outlined.LightMode,
                    contentDescription = null,
                    tint = TextMuted,
                    modifier = Modifier.size(15.dp),
                )
                Text(if (night) "Night" else "Day", color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (active.hasAnyUrl() && online[active.id] == false) {
            Row(
                modifier = Modifier.fillMaxWidth().background(DestructiveBg).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.CloudOff, contentDescription = null, tint = AlarmRed, modifier = Modifier.size(17.dp))
                Text(
                    when (FrigateApi.problemWith(active.id)) {
                        FrigateApi.SiteProblem.LOGIN -> "${active.name} didn't accept the login. Check the user and password in Settings."
                        FrigateApi.SiteProblem.CERTIFICATE -> "${active.name} uses its own certificate. Turn on Accept self-signed certificates in Settings."
                        null -> "Can't reach ${active.name}. Check your Wi-Fi or VPN."
                    },
                    color = TextBright,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun HeaderPill(onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .border(1.dp, Color(0x26FFFFFF), CircleShape)
            .clickable { onClick() }
            .heightIn(min = 34.dp)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
fun SwipeableLiveWallScreen(
    settings: AppSettings,
    cameras: Map<String, List<CameraInfo>>,
    events: Map<String, List<FrigateEvent>>,
    activeMotion: Map<String, Map<String, List<String>>>,
    haState: Map<String, HaSecuritySnapshot>,
    reconnectEpoch: Int,
    onSwitchSite: (String) -> Unit,
    onCycleGrid: () -> Unit,
    onToggleEco: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReview: () -> Unit,
    onToggleFloodlights: (String) -> Unit,
    onToggleAlarms: (String) -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onDismissAlert: (String) -> Unit,
    onTalk: (String, String) -> Unit,
    onOpenScrub: (String, String, Long) -> Unit,
    onOpenFullScreen: (String, String) -> Unit,
) {
    val sites = settings.sites
    val activeIdx = sites.indexOfFirst { it.id == settings.activeSiteId }.coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = activeIdx, pageCount = { sites.size.coerceAtLeast(1) })

    LaunchedEffect(activeIdx, sites.size) {
        if (activeIdx in sites.indices && pagerState.currentPage != activeIdx) pagerState.animateScrollToPage(activeIdx)
    }
    // Follow the page only once it has settled, or a tap on a far site would stop at the first one passed.
    LaunchedEffect(pagerState.settledPage, sites) {
        val site = sites.getOrNull(pagerState.settledPage)
        if (site != null && settings.activeSiteId != site.id) onSwitchSite(site.id)
    }

    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
        val site = sites.getOrNull(page) ?: settings.activeSite()
        LiveWallPage(
            settings = settings,
            site = site,
            allCameras = cameras,
            cameras = cameras[site.id].orEmpty(),
            events = events[site.id].orEmpty(),
            allMotion = activeMotion,
            ha = haState[site.id] ?: HaSecuritySnapshot(),
            reconnectEpoch = reconnectEpoch,
            onCycleGrid = onCycleGrid,
            onToggleEco = onToggleEco,
            onRefresh = onRefresh,
            onOpenSettings = onOpenSettings,
            onOpenReview = onOpenReview,
            onToggleFloodlights = { onToggleFloodlights(site.id) },
            onToggleAlarms = { onToggleAlarms(site.id) },
            onToggleFavorite = onToggleFavorite,
            onDismissAlert = onDismissAlert,
            onTalk = onTalk,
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
    allMotion: Map<String, Map<String, List<String>>>,
    ha: HaSecuritySnapshot,
    reconnectEpoch: Int,
    onCycleGrid: () -> Unit,
    onToggleEco: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReview: () -> Unit,
    onToggleFloodlights: () -> Unit,
    onToggleAlarms: () -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onDismissAlert: (String) -> Unit,
    onTalk: (String, String) -> Unit,
    onOpenScrub: (String, String, Long) -> Unit,
    onOpenFullScreen: (String, String) -> Unit,
) {
    val motion = allMotion[site.id].orEmpty()
    var selectedGroup by remember(site.id) { mutableStateOf("All") }
    val siteFavorites = remember(settings.favoriteCameras, site.id) {
        settings.favoriteCameras.filter { it.substringBefore(':') == site.id }
    }
    val groups = remember(cameras, siteFavorites) {
        buildList {
            add("All")
            if (siteFavorites.isNotEmpty()) add(FAVORITES)
            if (cameras.any { it.isOutdoor }) add("Outdoor")
            cameras.flatMap { it.groups }.forEach { add(it) }
        }.distinct()
    }
    if (selectedGroup !in groups) selectedGroup = "All"

    val shown: List<Pair<SiteConfig, CameraInfo>> = remember(
        cameras, selectedGroup, motion, site.id, siteFavorites,
        settings.autoBringActiveToTop, settings.customCameraOrder[site.id],
    ) {
        if (selectedGroup == FAVORITES) {
            siteFavorites.mapNotNull { key ->
                cameras.firstOrNull { it.id == key.substringAfter(':') }?.let { site to it }
            }
        } else {
            val order = settings.customCameraOrder[site.id].orEmpty().withIndex().associate { it.value to it.index }
            val ordered = if (order.isEmpty()) cameras else cameras.sortedBy { order[it.id] ?: 999 }
            val inGroup = when (selectedGroup) {
                "All" -> ordered
                "Outdoor" -> ordered.filter { it.isOutdoor }
                else -> ordered.filter { selectedGroup in it.groups }
            }
            (if (settings.autoBringActiveToTop) inGroup.sortedByDescending { it.id in motion } else inGroup).map { site to it }
        }
    }
    val siteAlerts = remember(settings.pendingAlerts, site.id) {
        settings.pendingAlerts.filter { it.siteId == site.id }
    }

    if (!site.hasAnyUrl()) {
        EmptyState(
            icon = Icons.Outlined.Videocam,
            title = "Connect your cameras",
            text = "Add the address of your Frigate server to see your cameras here.",
        ) { ShButton("Add Frigate address", onOpenSettings, variant = ShVariant.Primary) }
        return
    }
    if (cameras.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.Videocam,
            title = "Connecting to ${site.name}",
            text = site.baseUrl.ifBlank { site.externalUrl },
        ) { ShButton("Try again", onRefresh, icon = Icons.Outlined.Refresh) }
        return
    }

    val cols = settings.gridColumns
    val full: (androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan) = { GridItemSpan(maxLineSpan) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(cols),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize().background(BgDark),
    ) {
        if (siteAlerts.isNotEmpty()) {
            val latest = siteAlerts.first()
            item(key = "alertStrip:${latest.id}", span = full) {
                CompactSwipeAlertBanner(
                    alert = latest,
                    totalCount = siteAlerts.size,
                    onTap = onOpenReview,
                    onDismiss = { onDismissAlert(latest.id) },
                )
            }
        }

        if (site.hasHaConfigured() && (site.floodlightsEntity.isNotBlank() || site.alarmsEntity.isNotBlank())) {
            item(key = "ha", span = full) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (site.floodlightsEntity.isNotBlank()) {
                        ShButton(
                            if (ha.floodlightsOn) "Turn lights off" else "Floodlights",
                            onToggleFloodlights,
                            Modifier.weight(1f),
                            variant = if (ha.floodlightsOn) ShVariant.Primary else ShVariant.Outline,
                            icon = Icons.Outlined.Lightbulb,
                            enabled = ha.connected && !ha.busy,
                        )
                    }
                    if (site.alarmsEntity.isNotBlank()) {
                        ShButton(
                            if (ha.alarmsOn) "Stop siren" else "Siren",
                            onToggleAlarms,
                            Modifier.weight(1f),
                            variant = if (ha.alarmsOn) ShVariant.Destructive else ShVariant.Outline,
                            icon = Icons.Outlined.Campaign,
                            enabled = ha.connected && !ha.busy,
                        )
                    }
                }
            }
        }

        item(key = "title", span = full) {
            Row(
                modifier = Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    if (selectedGroup == "All") "All cameras" else friendlyLabel(selectedGroup),
                    color = TextBright,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                UniFiFilterPill(
                    text = if (settings.ecoMode) "Eco" else "Live",
                    selected = settings.ecoMode,
                    onClick = onToggleEco,
                )
                ShIconButton(
                    icon = when (cols) { 1 -> Icons.Outlined.ViewAgenda; 2 -> Icons.Outlined.GridView; else -> Icons.Outlined.ViewModule },
                    label = "Change grid size",
                    onClick = onCycleGrid,
                    tint = TextMuted,
                    outlined = false,
                )
                ShIconButton(Icons.Outlined.Refresh, "Refresh", onRefresh, tint = TextMuted, outlined = false)
            }
        }
        if (groups.size > 1) {
            item(key = "groups", span = full) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(groups) { g -> UniFiFilterPill(friendlyLabel(g), selectedGroup == g) { selectedGroup = g } }
                }
            }
        }

        cameraItems(shown, cols, false, allMotion, settings, reconnectEpoch, onToggleFavorite, onOpenScrub, onOpenFullScreen)

        if (events.isNotEmpty()) {
            item(key = "recentTitle", span = full) {
                Row(modifier = Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent", color = TextBright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    ShButton("See all", onOpenReview, variant = ShVariant.Ghost)
                }
            }
            item(key = "recent", span = full) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(events.take(15), key = { it.id }) { ev ->
                        ThumbCard(
                            model = FrigateApi.thumbnailUrl(site, ev.id),
                            title = ev.plate ?: ev.subLabel ?: friendlyLabel(ev.label),
                            time = formatAgo(ev.startTime.toLong()),
                            modifier = Modifier.size(150.dp, 92.dp),
                            onClick = { onOpenScrub(site.id, ev.camera, ev.startTime.toLong() - 5) },
                        )
                    }
                }
            }
        }
    }
}

private fun LazyGridScope.cameraItems(
    shown: List<Pair<SiteConfig, CameraInfo>>,
    cols: Int,
    firstIsLarge: Boolean,
    motion: Map<String, Map<String, List<String>>>,
    settings: AppSettings,
    reconnectEpoch: Int,
    onToggleFavorite: (String, String) -> Unit,
    onOpenScrub: (String, String, Long) -> Unit,
    onOpenFullScreen: (String, String) -> Unit,
) {
    val large = firstIsLarge && cols > 1 && shown.size >= 3
    items(
        items = shown,
        key = { "${it.first.id}:${it.second.id}" },
        span = { GridItemSpan(if (large && it === shown.first()) maxLineSpan else 1) },
    ) { entry ->
        val (site, cam) = entry
        CameraLiveCard(
            site = site,
            camera = cam,
            activeLabels = motion[site.id]?.get(cam.id).orEmpty(),
            reconnectEpoch = reconnectEpoch,
            isFavorite = "${site.id}:${cam.id}" in settings.favoriteCameras,
            compact = cols == 3 && !(large && entry === shown.first()),
            ecoMode = settings.ecoMode,
            onToggleFavorite = { onToggleFavorite(site.id, cam.id) },
            onClick = { onOpenScrub(site.id, cam.id, System.currentTimeMillis() / 1000L - 45) },
            onExpand = { onOpenFullScreen(site.id, cam.id) },
        )
    }
}

/** Compact 1-line swipe-to-dismiss alert strip so cameras stay front-and-center on the Live wall. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactSwipeAlertBanner(
    alert: PendingAlert,
    totalCount: Int,
    onTap: () -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.StartToEnd || value == SwipeToDismissBoxValue.EndToStart) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onDismiss()
                true
            } else false
        },
    )
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(10.dp))
                    .background(DestructiveBg)
                    .padding(horizontal = 14.dp),
                contentAlignment = if (state.dismissDirection == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Text("Dismiss", color = TextBright, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(PanelDark)
                .border(1.dp, AlarmRed.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                .clickable { onTap() }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(AlarmRed))
            Text(
                text = "${alert.kindLabel} · ${friendlyCameraName(alert.camera)}",
                color = TextBright,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(formatAgo(alert.timestampSec), color = TextMuted, fontSize = 11.5.sp)
            if (totalCount > 1) {
                ShBadge("+${totalCount - 1}", alert = true)
            }
        }
    }
}

/** Picture with its name and time along the bottom, as used for detections everywhere. */
@Composable
fun ThumbCard(model: Any?, title: String, time: String, modifier: Modifier = Modifier, borderColor: Color = UniFiHairline, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(CardDark)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable { onClick() }
    ) {
        AsyncImage(model = model, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        PictureCaption(title, time, Modifier.align(Alignment.BottomStart))
    }
}

@Composable
private fun PictureCaption(title: String, trailing: String?, modifier: Modifier = Modifier, fontSize: Int = 13) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000))))
            .padding(start = 9.dp, end = 9.dp, top = 16.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = TextBright, fontSize = fontSize.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = UniFiBlueSoft, fontSize = (fontSize - 1).sp, maxLines = 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CameraLiveCard(
    site: SiteConfig,
    camera: CameraInfo,
    activeLabels: List<String>,
    reconnectEpoch: Int,
    onClick: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    isFavorite: Boolean = false,
    compact: Boolean = false,
    ecoMode: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
) {
    val hasPerson = "person" in activeLabels
    val streamLive = shouldStreamLive(ecoMode = ecoMode, hasMotion = activeLabels.isNotEmpty())
    val border = when {
        hasPerson -> AlarmRed
        activeLabels.isNotEmpty() -> AccentCyan
        else -> UniFiHairline
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black)
            .border(if (activeLabels.isEmpty()) 1.dp else 2.dp, border, RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onDoubleClick = onExpand),
    ) {
        if (streamLive) {
            LiveCameraPlayer(
                site = site,
                streamName = camera.subStream,
                modifier = Modifier.fillMaxSize(),
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
                snapshotCameraId = camera.id,
            )
        } else {
            EcoCameraPreview(
                site = site,
                cameraId = camera.id,
                modifier = Modifier.fillMaxSize(),
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
            )
        }
        PictureCaption(
            title = camera.label,
            trailing = if (compact) null else activeLabels.firstOrNull()?.let(::friendlyLabel),
            modifier = Modifier.align(Alignment.BottomStart),
            fontSize = if (compact) 11 else 13,
        )
        if (!compact) {
            Row(Modifier.align(Alignment.TopEnd)) {
                if (onToggleFavorite != null) {
                    PictureIcon(
                        if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        if (isFavorite) "Remove from favorites" else "Add to favorites",
                        onToggleFavorite,
                    )
                }
                PictureIcon(Icons.Outlined.Fullscreen, "Full screen", onExpand)
            }
        }
    }
}

/** Small label over a picture or video. */
@Composable
fun PictureTag(text: String, modifier: Modifier = Modifier, dot: Color? = null) {
    Row(
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(UniFiGlass).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (dot != null) Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
        Text(text, color = TextBright, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun PictureIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(Color(0x800A0A0A)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = TextBright, modifier = Modifier.size(17.dp))
        }
    }
}

@Composable
fun EmptyState(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, action: @Composable () -> Unit = {}) {
    Box(Modifier.fillMaxSize().background(BgDark).padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(CardDark), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = TextBright, modifier = Modifier.size(22.dp))
            }
            Text(title, color = TextBright, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(text, color = TextMuted, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
            Spacer(Modifier.height(4.dp))
            action()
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
    onSetLock: (Boolean) -> Unit,
    onSpeakTts: (String) -> Unit,
    onToast: (String) -> Unit,
    onOpenScrub: (String, Long) -> Unit,
    onOpenFullScreen: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val outdoorCams = remember(cameras) { cameras.filter { it.isOutdoor }.ifEmpty { cameras.take(6) } }
    val hasHa = site.hasHaConfigured()
    val ready = haState.connected && !haState.busy
    var talkingCamId by remember(site.id) { mutableStateOf<String?>(null) }
    var confirmUnlock by remember { mutableStateOf(false) }
    val talkSession = remember(site.id) { TwoWayTalkSession() }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) onToast("Allow the microphone to talk through a camera")
    }
    DisposableEffect(talkSession) { onDispose { talkSession.stop() } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgDark),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!hasHa) {
            item {
                ShCard {
                    ShCardTitle("Doors, lights and sirens", "Connect Home Assistant to control them from here.")
                    ShButton("Connect Home Assistant", onOpenSettings, variant = ShVariant.Primary)
                }
            }
        } else {
            if (site.lockEntity.isNotBlank()) {
                item {
                    ShCard {
                        ShCardTitle(
                            friendlyCameraName(site.lockEntity.substringAfter('.')),
                            if (haState.lockLocked == null) "Home Assistant can't say whether it is locked." else null,
                        ) {
                            when (haState.lockLocked) {
                                true -> ShBadge("Locked", dot = LiveGreen)
                                false -> ShBadge("Unlocked", alert = true)
                                null -> ShBadge("Unknown", dot = WarnAmber)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (haState.lockLocked != true) {
                                ShButton("Lock", { onSetLock(true) }, Modifier.weight(1f), ShVariant.Primary, Icons.Outlined.Lock, enabled = !haState.busy)
                            }
                            if (haState.lockLocked != false) {
                                ShButton("Unlock", { confirmUnlock = true }, Modifier.weight(1f), icon = Icons.Outlined.LockOpen, enabled = !haState.busy)
                            }
                        }
                    }
                }
            }
            item {
                ShCard {
                    ShCardTitle("Home Assistant") {
                        ShBadge(
                            if (!haState.connected) "Not reachable" else if (HomeAssistantApi.isUsingHaCloud(site)) "Connected by cloud" else "Connected",
                            dot = if (haState.connected) LiveGreen else WarnAmber,
                        )
                    }
                    haState.alarmPanelState?.let { SettingLine("Alarm", friendlyLabel(it)) }
                    if (site.floodlightsEntity.isNotBlank()) {
                        SettingSwitch("Floodlights", null, haState.floodlightsOn, enabled = ready) { onToggleFloodlights() }
                    }
                    if (site.indoorLightsEntity.isNotBlank()) {
                        SettingSwitch("Indoor lights", null, haState.indoorLightsOn, enabled = ready) { onToggleIndoorLights() }
                    }
                    if (site.alarmsEntity.isNotBlank()) {
                        ShButton(
                            if (haState.alarmsOn) "Stop siren" else "Sound siren",
                            onToggleAlarms,
                            Modifier.fillMaxWidth(),
                            variant = if (haState.alarmsOn) ShVariant.Destructive else ShVariant.Outline,
                            icon = Icons.Outlined.Campaign,
                            enabled = ready,
                        )
                    }
                }
            }
            if (site.ttsScriptEntity.isNotBlank()) {
                item {
                    ShCard {
                        ShCardTitle("Say something", "Plays through the camera speakers.")
                        SPEAK_PHRASES.forEach { msg ->
                            ShButton(msg, { onSpeakTts(msg) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.RecordVoiceOver)
                        }
                    }
                }
            }
        }

        if (outdoorCams.isNotEmpty()) {
            item { Text("Talk through a camera", color = TextBright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
        }
        items(outdoorCams, key = { "sec:${site.id}:${it.id}" }) { cam ->
            val talking = talkingCamId == cam.id
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CameraLiveCard(
                    site = site,
                    camera = cam,
                    activeLabels = motion[cam.id].orEmpty(),
                    reconnectEpoch = reconnectEpoch,
                    onClick = { onOpenScrub(cam.id, System.currentTimeMillis() / 1000L - 45) },
                    onExpand = { onOpenFullScreen(cam.id) },
                )
                ShButton(
                    if (talking) "Stop talking" else "Talk",
                    onClick = {
                        talkSession.stop()
                        if (talking) {
                            talkingCamId = null
                        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            talkingCamId = cam.id
                            talkSession.start(scope, site, cam, onStatus = onToast, onEnded = { if (talkingCamId == cam.id) talkingCamId = null })
                        } else {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    variant = if (talking) ShVariant.Destructive else ShVariant.Outline,
                    icon = Icons.Outlined.Mic,
                )
            }
        }
    }

    if (confirmUnlock) {
        ConfirmDialog(
            title = "Unlock ${friendlyCameraName(site.lockEntity.substringAfter('.'))}?",
            text = "This unlocks the real door at ${site.name} right away.",
            confirm = "Unlock",
            destructive = true,
            onDismiss = { confirmUnlock = false },
            onConfirm = { onSetLock(false) },
        )
    }
}

val SPEAK_PHRASES = listOf("Can I help you?", "Please leave delivery at the door.", "You are being recorded.")

@Composable
fun SettingLine(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(value, color = TextMuted, fontSize = 14.sp)
    }
}
