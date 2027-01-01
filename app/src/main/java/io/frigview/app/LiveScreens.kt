package io.frigview.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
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
    Column(Modifier.fillMaxWidth().background(BgDark).windowInsetsPadding(screenEdges().only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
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
                        FrigateApi.SiteProblem.CERTIFICATE -> "This phone doesn't know the certificate of ${active.name}. Press Test in Settings to look at it."
                        FrigateApi.SiteProblem.UNENCRYPTED -> "${active.name} only answers without encryption, so your login wasn't sent. You can allow that in Settings."
                        FrigateApi.SiteProblem.NEEDS_HTTPS -> "${active.name} only answers without encryption, so your login wasn't sent. Outside your own network its address has to start with https://."
                        FrigateApi.SiteProblem.ADDRESS -> "The address of ${active.name} can't be used. Check it in Settings."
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
            .heightIn(min = 40.dp)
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
    onToggleHideCamera: (String, String) -> Unit,
    onShowAllCameras: (String) -> Unit,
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
            onToggleHideCamera = onToggleHideCamera,
            onShowAllCameras = { onShowAllCameras(site.id) },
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
    onToggleHideCamera: (String, String) -> Unit,
    onShowAllCameras: () -> Unit,
    onDismissAlert: (String) -> Unit,
    onTalk: (String, String) -> Unit,
    onOpenScrub: (String, String, Long) -> Unit,
    onOpenFullScreen: (String, String) -> Unit,
) {
    val motion = allMotion[site.id].orEmpty()
    var selectedGroup by remember(site.id) { mutableStateOf("All") }
    var showVisibilityDialog by remember(site.id) { mutableStateOf(false) }
    val visibleCameras = remember(cameras, site.id, settings.hiddenCameras) {
        filterVisibleCameras(cameras, site.id, settings.hiddenCameras)
    }
    val hiddenCount = (cameras.size - visibleCameras.size).coerceAtLeast(0)
    val siteFavorites = remember(settings.favoriteCameras, site.id) {
        settings.favoriteCameras.filter { it.substringBefore(':') == site.id }
    }
    val groups = remember(visibleCameras, siteFavorites) {
        buildList {
            add("All")
            if (siteFavorites.isNotEmpty()) add(FAVORITES)
            if (visibleCameras.any { it.isOutdoor }) add("Outdoor")
            visibleCameras.flatMap { it.groups }.forEach { add(it) }
        }.distinct()
    }
    if (selectedGroup !in groups) selectedGroup = "All"

    val shown: List<Pair<SiteConfig, CameraInfo>> = remember(
        visibleCameras, selectedGroup, motion, site.id, siteFavorites,
        settings.autoBringActiveToTop, settings.customCameraOrder[site.id],
    ) {
        if (selectedGroup == FAVORITES) {
            siteFavorites.mapNotNull { key ->
                visibleCameras.firstOrNull { it.id == key.substringAfter(':') }?.let { site to it }
            }
        } else {
            val order = settings.customCameraOrder[site.id].orEmpty().withIndex().associate { it.value to it.index }
            val ordered = if (order.isEmpty()) visibleCameras else visibleCameras.sortedBy { order[it.id] ?: 999 }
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
                            when (ha.floodlightsOn) { true -> "Turn lights off"; false -> "Floodlights"; null -> "Floodlights: unknown" },
                            onToggleFloodlights,
                            Modifier.weight(1f),
                            variant = if (ha.floodlightsOn == true) ShVariant.Primary else ShVariant.Outline,
                            icon = Icons.Outlined.Lightbulb,
                            enabled = ha.connected && !ha.busy,
                        )
                    }
                    if (site.alarmsEntity.isNotBlank()) {
                        ShButton(
                            when (ha.alarmsOn) { true -> "Stop siren"; false -> "Siren"; null -> "Siren: unknown" },
                            onToggleAlarms,
                            Modifier.weight(1f),
                            variant = if (ha.alarmsOn == true) ShVariant.Destructive else ShVariant.Outline,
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
                    icon = if (hiddenCount > 0) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    label = if (hiddenCount > 0) "Manage cameras ($hiddenCount hidden)" else "Show or hide cameras",
                    onClick = { showVisibilityDialog = true },
                    tint = if (hiddenCount > 0) AccentCyan else TextMuted,
                    outlined = false,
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

        if (shown.isEmpty() && hiddenCount > 0) {
            item(key = "allHidden", span = full) {
                ShCard {
                    ShCardTitle("All cameras are hidden", "Turn cameras back on to see them on the main view.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShButton("Show all", onShowAllCameras, Modifier.weight(1f), ShVariant.Primary)
                        ShButton("Pick cameras", { showVisibilityDialog = true }, Modifier.weight(1f))
                    }
                }
            }
        } else {
            cameraItems(shown, cols, false, allMotion, settings, reconnectEpoch, onToggleFavorite, onOpenScrub, onOpenFullScreen)
        }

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

    if (showVisibilityDialog) {
        CameraVisibilityDialog(
            site = site,
            cameras = cameras,
            hiddenCameras = settings.hiddenCameras,
            onToggle = { camId -> onToggleHideCamera(site.id, camId) },
            onShowAll = onShowAllCameras,
            onDismiss = { showVisibilityDialog = false },
        )
    }
}

@Composable
private fun CameraVisibilityDialog(
    site: SiteConfig,
    cameras: List<CameraInfo>,
    hiddenCameras: Set<String>,
    onToggle: (String) -> Unit,
    onShowAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hiddenCount = cameras.count { "${site.id}:${it.id}" in hiddenCameras }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        shape = RoundedCornerShape(12.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Cameras on main view", color = TextBright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (hiddenCount > 0) ShBadge("$hiddenCount hidden")
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(cameras, key = { it.id }) { cam ->
                    val visible = "${site.id}:${cam.id}" !in hiddenCameras
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onToggle(cam.id) }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(cam.label, color = if (visible) TextBright else TextMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            if (cam.groups.isNotEmpty()) {
                                Text(cam.groups.joinToString(" · ") { friendlyLabel(it) }, color = TextMuted, fontSize = 12.sp)
                            }
                        }
                        Switch(checked = visible, onCheckedChange = { onToggle(cam.id) })
                    }
                }
            }
        },
        dismissButton = if (hiddenCount > 0) {
            { ShButton("Show all", onShowAll) }
        } else null,
        confirmButton = { ShButton("Done", onDismiss, variant = ShVariant.Primary) },
    )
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
            onClick = { onOpenFullScreen(site.id, cam.id) },
            onScrub = { onOpenScrub(site.id, cam.id, System.currentTimeMillis() / 1000L - 45) },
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
    onScrub: () -> Unit,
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
            .combinedClickable(onClick = onClick, onDoubleClick = onScrub),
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
                PictureIcon(Icons.Outlined.History, "Look back", onScrub)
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
        Modifier.size(40.dp).clip(CircleShape).clickable { onClick() },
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OutdoorSecurityScreen(
    site: SiteConfig,
    cameras: List<CameraInfo>,
    motion: Map<String, List<String>>,
    haState: HaSecuritySnapshot,
    reconnectEpoch: Int,
    onOpenSettings: () -> Unit,
    onSaveSite: (SiteConfig) -> Unit,
    onSaveHomeLayout: (List<String>, Map<String, String>) -> Unit,
    onToggleAlarms: () -> Unit,
    onToggleFloodlights: () -> Unit,
    onToggleCameraLight: (String) -> Unit,
    onToggleCameraSiren: (String) -> Unit,
    onSetLock: (Boolean, Boolean) -> Unit,
    onSpeakTts: (String) -> Unit,
    onToast: (String) -> Unit,
    onOpenScrub: (String, Long) -> Unit,
    onOpenFullScreen: (String) -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val baseShownCams = remember(cameras, site.homeCameras) { selectHomeConsoleCameras(cameras, site.homeCameras) }
    val hasHa = site.hasHaConfigured()
    val ready = haState.connected && !haState.busy
    var talkingCamId by remember(site.id) { mutableStateOf<String?>(null) }
    var pendingTalkCam by remember(site.id) { mutableStateOf<CameraInfo?>(null) }
    var askDoor by remember(site.id) { mutableStateOf<DoorAsk?>(null) }
    var showConfig by remember(site.id) { mutableStateOf(false) }

    // Interactive Edit Layout state: drag-and-drop reorder + expand/shrink per camera
    var editLayout by remember(site.id) { mutableStateOf(false) }
    var liveOrder by remember(site.id, baseShownCams) { mutableStateOf(baseShownCams.map { it.id }) }
    var liveSizes by remember(site.id, site.homeCameraSizes) { mutableStateOf(site.homeCameraSizes) }
    var draggingId by remember(site.id) { mutableStateOf<String?>(null) }
    var fingerInGrid by remember { mutableStateOf(Offset.Zero) }
    var grabOffset by remember { mutableStateOf(Offset.Zero) }
    var lastSwapWallMs by remember { mutableLongStateOf(0L) }
    var gridCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val tileRects = remember(site.id) { mutableStateMapOf<String, Rect>() }

    val shownCams = remember(baseShownCams, liveOrder) {
        val byId = baseShownCams.associateBy { it.id }
        val ordered = liveOrder.mapNotNull { byId[it] }
        val extras = baseShownCams.filter { it.id !in liveOrder }
        ordered + extras
    }
    val latestOrder by rememberUpdatedState(shownCams.map { it.id })
    val latestSizes by rememberUpdatedState(liveSizes)
    val latestSite by rememberUpdatedState(site)

    fun persistLayout(order: List<String> = latestOrder, sizes: Map<String, String> = latestSizes) {
        onSaveHomeLayout(
            order,
            sizes.filterValues { HomeTileSize.fromStored(it) != HomeTileSize.NORMAL },
        )
    }

    fun resizeCamera(camId: String, delta: Int) {
        val cur = HomeTileSize.fromStored(liveSizes[camId])
        val next = stepHomeTileSize(cur, delta)
        if (next == cur) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val updated = if (next == HomeTileSize.NORMAL) liveSizes - camId else liveSizes + (camId to next.name)
        liveSizes = updated
        persistLayout(sizes = updated)
    }

    val talkSession = rememberTalkSession(site.id) { talkingCamId = null }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val cam = pendingTalkCam
        pendingTalkCam = null
        if (granted && cam != null) {
            talkingCamId = cam.id
            talkSession.start(scope, site, cam, onStatus = onToast, onEnded = { if (talkingCamId == cam.id) talkingCamId = null })
        } else if (!granted) {
            onToast("Allow the microphone to talk through a camera")
        }
    }

    fun toggleCamTalk(cam: CameraInfo) {
        val wasTalking = talkingCamId == cam.id
        talkSession.stop()
        if (wasTalking) {
            talkingCamId = null
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            talkingCamId = cam.id
            talkSession.start(scope, site, cam, onStatus = onToast, onEnded = { if (talkingCamId == cam.id) talkingCamId = null })
        } else {
            pendingTalkCam = cam
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val door1Label = site.lockEntityLabel.ifBlank { "Front door" }
    val door2Label = site.secondLockEntityLabel.ifBlank { "Entrance" }

    // Single non-scrolling Home Console: all picked cameras + per-camera controls fit cleanly above the 4-key action dock.
    val console: @Composable ColumnScope.(Boolean) -> Unit = { short ->
        val packedRows = remember(shownCams, liveSizes, short) { packHomeConsoleRows(shownCams, liveSizes, short) }
        // Slim 1-line console header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (editLayout) "Drag to reorder · +/- to resize"
                else if (site.homeCameras.isEmpty()) "Outdoor · ${shownCams.size}"
                else "Home · ${shownCams.size}",
                color = if (editLayout) AccentCyan else TextBright,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (editLayout && liveSizes.isNotEmpty()) {
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        liveSizes = emptyMap()
                        persistLayout(sizes = emptyMap())
                    },
                    color = CardDark,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                ) {
                    Text("Reset", color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
                }
            } else if (!editLayout && hasHa) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(CardDark)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(if (haState.connected) LiveGreen else WarnAmber))
                    Text(if (haState.connected) "Devices" else "Devices offline", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }
            if (shownCams.isNotEmpty()) {
                Surface(
                    onClick = {
                        editLayout = !editLayout
                        if (!editLayout) draggingId = null
                    },
                    color = if (editLayout) AccentCyan else CardDark,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, if (editLayout) AccentCyan else UniFiHairline),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            if (editLayout) Icons.Outlined.Check else Icons.Outlined.DashboardCustomize,
                            contentDescription = if (editLayout) "Finish layout edit" else "Edit camera layout",
                            tint = if (editLayout) PrimaryFg else TextBright,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            if (editLayout) "Done" else "Layout",
                            color = if (editLayout) PrimaryFg else TextBright,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            if (!editLayout) {
                Surface(
                    onClick = { showConfig = true },
                    color = CardDark,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Outlined.Tune, contentDescription = "Configure Home console", tint = TextBright, modifier = Modifier.size(15.dp))
                        Text("Configure", color = TextBright, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        if (hasHa && haState.problem != null) {
            Text("Home Assistant: ${haState.problem}", color = AlarmRed, fontSize = 12.sp, lineHeight = 16.sp)
        }

        // Auto-fit zero-scroll camera grid with drag-and-drop reorder + per-camera expand/shrink
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onGloballyPositioned { gridCoords = it }
                .pointerInput(editLayout) {
                    if (!editLayout) return@pointerInput
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val hit = tileRects.entries.firstOrNull { (_, rect) -> rect.contains(startOffset) }
                            if (hit != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                draggingId = hit.key
                                fingerInGrid = startOffset
                                grabOffset = startOffset - hit.value.topLeft
                            }
                        },
                        onDrag = { change, dragAmount ->
                            val active = draggingId ?: return@detectDragGestures
                            change.consume()
                            fingerInGrid += dragAmount
                            val now = System.currentTimeMillis()
                            if (now - lastSwapWallMs >= 140L) {
                                val target = tileRects.entries.firstOrNull { (id, rect) ->
                                    id != active && rect.contains(fingerInGrid)
                                }?.key
                                if (target != null) {
                                    lastSwapWallMs = now
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    liveOrder = moveHomeCamera(latestOrder, active, target)
                                }
                            }
                        },
                        onDragEnd = {
                            if (draggingId != null) {
                                draggingId = null
                                persistLayout()
                            }
                        },
                        onDragCancel = {
                            if (draggingId != null) {
                                draggingId = null
                                persistLayout()
                            }
                        },
                    )
                },
        ) {
            if (shownCams.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.Videocam,
                    title = "No cameras picked yet",
                    text = "Tap Configure to choose which cameras show up on your Home console.",
                ) {
                    ShButton("Configure Home", { showConfig = true }, variant = ShVariant.Primary)
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    packedRows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth().weight(row.rowWeight),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            row.items.forEach { (cam, tileSize) ->
                                val isDragged = draggingId == cam.id
                                val myRect = tileRects[cam.id]
                                val dragTranslation = if (isDragged && myRect != null) {
                                    fingerInGrid - myRect.topLeft - grabOffset
                                } else Offset.Zero
                                HomeConsoleCameraTile(
                                    site = site,
                                    camera = cam,
                                    tileSize = tileSize,
                                    activeLabels = motion[cam.id].orEmpty(),
                                    reconnectEpoch = reconnectEpoch,
                                    talking = talkingCamId == cam.id,
                                    hasCamLight = !site.cameraLightEntities[cam.id].isNullOrBlank(),
                                    camLightOn = haState.cameraLightsOn[cam.id],
                                    hasCamSiren = !site.cameraSirenEntities[cam.id].isNullOrBlank(),
                                    camSirenOn = haState.cameraSirensOn[cam.id],
                                    hasTts = hasHa && site.ttsScriptEntity.isNotBlank(),
                                    haReady = ready,
                                    compact = row.items.size >= 3 || tileSize == HomeTileSize.SMALL,
                                    editMode = editLayout,
                                    isDragged = isDragged,
                                    onShrink = { resizeCamera(cam.id, -1) },
                                    onExpand = { resizeCamera(cam.id, +1) },
                                    onLongPressEdit = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        editLayout = true
                                    },
                                    onTalk = { toggleCamTalk(cam) },
                                    onToggleLight = { onToggleCameraLight(cam.id) },
                                    onToggleSiren = { onToggleCameraSiren(cam.id) },
                                    onSpeakTts = onSpeakTts,
                                    onScrub = { onOpenScrub(cam.id, System.currentTimeMillis() / 1000L - 45) },
                                    onFullScreen = { onOpenFullScreen(cam.id) },
                                    modifier = Modifier
                                        .weight(tileSize.colWeight)
                                        .fillMaxHeight()
                                        .zIndex(if (isDragged) 10f else 0f)
                                        .onGloballyPositioned { coords ->
                                            val parent = gridCoords
                                            if (parent != null && parent.isAttached && coords.isAttached) {
                                                tileRects[cam.id] = parent.localBoundingBoxOf(coords, clipBounds = false)
                                            }
                                        }
                                        .graphicsLayer {
                                            translationX = dragTranslation.x
                                            translationY = dragTranslation.y
                                            scaleX = if (isDragged) 1.04f else 1f
                                            scaleY = if (isDragged) 1.04f else 1f
                                            alpha = if (draggingId != null && !isDragged) 0.82f else 1f
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }

    }

    // Fixed 4-key dock: Front Door · Entrance Door · All Siren · All Floodlights (never scrolls!)
    val dock: @Composable (Modifier) -> Unit = { key ->
            // A state from before the connection was lost says nothing about the door now.
            listOf(
                DoorAsk(door1Label, site.lockEntity, haState.lockLocked.takeIf { haState.connected }, second = false),
                DoorAsk(door2Label, site.secondLockEntity, haState.secondLockLocked.takeIf { haState.connected }, second = true),
            ).forEach { door ->
                val configured = hasHa && door.entity.isNotBlank()
                val oneWay = doorWords(door.entity).second == null
                val isOpen = door.locked == false
                HomeActionKey(
                    icon = if (isOpen || oneWay) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                    label = door.label,
                    statusText = if (!configured) "Set up" else door.statusText(),
                    statusDot = when {
                        !configured || oneWay -> null
                        door.locked == true -> LiveGreen
                        isOpen -> AlarmRed
                        else -> WarnAmber
                    },
                    active = isOpen,
                    danger = false,
                    enabled = !haState.busy,
                    modifier = key,
                    onClick = { if (configured) askDoor = door else showConfig = true },
                )
            }

            val sirenConfigured = hasHa && site.alarmsEntity.isNotBlank()
            HomeActionKey(
                icon = Icons.Outlined.Campaign,
                label = if (haState.alarmsOn == true) "Stop siren" else "All siren",
                statusText = if (!sirenConfigured) "Set up" else onOffWord(haState.alarmsOn),
                statusDot = if (!sirenConfigured) null else when (haState.alarmsOn) { true -> AlarmRed; false -> null; null -> WarnAmber },
                active = haState.alarmsOn == true,
                danger = haState.alarmsOn == true,
                enabled = !haState.busy,
                modifier = key,
                onClick = {
                    if (!sirenConfigured) showConfig = true else onToggleAlarms()
                },
            )

            val lightsConfigured = hasHa && site.floodlightsEntity.isNotBlank()
            HomeActionKey(
                icon = Icons.Outlined.Lightbulb,
                label = if (haState.floodlightsOn == true) "Lights off" else "Floodlights",
                statusText = if (!lightsConfigured) "Set up" else onOffWord(haState.floodlightsOn),
                statusDot = if (!lightsConfigured || haState.floodlightsOn == false) null else WarnAmber,
                active = haState.floodlightsOn == true,
                danger = false,
                enabled = !haState.busy,
                modifier = key,
                onClick = {
                    if (!lightsConfigured) showConfig = true else onToggleFloodlights()
                },
            )
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(BgDark).padding(horizontal = 10.dp, vertical = 6.dp)) {
        // A phone on its side: the dock goes next to the cameras, or there would be hardly any picture left.
        if (maxHeight < 360.dp && maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) { console(true) }
                Column(Modifier.width(96.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) { dock(Modifier.weight(1f).fillMaxWidth()) }
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                console(false)
                Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { dock(Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }

    askDoor?.let { door -> DoorDialog(door, site.name, onDismiss = { askDoor = null }) { lock -> onSetLock(lock, door.second) } }

    if (showConfig) {
        HomeConsoleConfigDialog(
            site = site,
            cameras = cameras,
            onOpenSettings = { showConfig = false; onOpenSettings() },
            onSave = { updated ->
                onSaveSite(updated)
                showConfig = false
            },
            onDismiss = { showConfig = false },
        )
    }
}

private fun onOffWord(on: Boolean?) = when (on) { true -> "ON"; false -> "Off"; null -> "Unknown" }

/** A door as it was when tapped. [locked] is null when its state isn't known. */
private data class DoorAsk(val label: String, val entity: String, val locked: Boolean?, val second: Boolean) {
    fun statusText(): String = when (doorWords(entity).second) {
        null -> "Open"
        "Close" -> when (locked) { true -> "Closed"; false -> "Open"; null -> "Unknown" }
        else -> when (locked) { true -> "Locked"; false -> "Unlocked"; null -> "Unknown" }
    }
}

/** Always names what will happen. With the state unknown it offers both, rather than guess. */
@Composable
private fun DoorDialog(door: DoorAsk, siteName: String, onDismiss: () -> Unit, onSetLock: (Boolean) -> Unit) {
    val (open, close) = doorWords(door.entity)
    if (close != null && door.locked == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = PanelDark,
            title = { Text(door.label, color = TextBright, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Home Assistant hasn't said what state it is in at $siteName.", color = TextMuted, fontSize = 14.sp, lineHeight = 20.sp)
                    ShButton(close, { onDismiss(); onSetLock(true) }, Modifier.fillMaxWidth(), ShVariant.Primary)
                    ShButton(open, { onDismiss(); onSetLock(false) }, Modifier.fillMaxWidth(), ShVariant.Destructive)
                }
            },
            confirmButton = { ShButton("Cancel", onDismiss) },
        )
    } else {
        val lock = close != null && door.locked == false
        val word = if (lock) close!! else open
        ConfirmDialog(
            title = "$word ${door.label}?",
            text = "This happens at $siteName right away.",
            confirm = word,
            destructive = !lock,
            onDismiss = onDismiss,
            onConfirm = { onSetLock(lock) },
        )
    }
}

private class TileAction(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val label: String,
    val tint: Color = TextBright,
    val bg: Color = CardDark,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeConsoleCameraTile(
    site: SiteConfig,
    camera: CameraInfo,
    tileSize: HomeTileSize,
    activeLabels: List<String>,
    reconnectEpoch: Int,
    talking: Boolean,
    hasCamLight: Boolean,
    camLightOn: Boolean?,
    hasCamSiren: Boolean,
    camSirenOn: Boolean?,
    hasTts: Boolean,
    haReady: Boolean,
    compact: Boolean,
    editMode: Boolean,
    isDragged: Boolean,
    onShrink: () -> Unit,
    onExpand: () -> Unit,
    onLongPressEdit: () -> Unit,
    onTalk: () -> Unit,
    onToggleLight: () -> Unit,
    onToggleSiren: () -> Unit,
    onSpeakTts: (String) -> Unit,
    onScrub: () -> Unit,
    onFullScreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var ttsMenuOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    val hasPerson = "person" in activeLabels
    val border = when {
        isDragged -> AccentCyan
        editMode -> AccentCyan.copy(alpha = 0.65f)
        talking -> AlarmRed
        hasPerson -> AlarmRed
        activeLabels.isNotEmpty() -> AccentCyan
        else -> UniFiHairline
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(PanelDark)
            .border(if (activeLabels.isEmpty() && !talking && !editMode) 1.dp else 2.dp, border, RoundedCornerShape(10.dp)),
    ) {
        // Live Video filling available tile height
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black)
                .then(
                    if (editMode) Modifier
                    else Modifier.combinedClickable(
                        onClick = onFullScreen,
                        onDoubleClick = onScrub,
                        onLongClick = onLongPressEdit,
                    )
                ),
        ) {
            LiveCameraPlayer(
                site = site,
                streamName = camera.subStream,
                modifier = Modifier.fillMaxSize(),
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
                snapshotCameraId = camera.id,
            )
            PictureCaption(
                title = camera.label,
                trailing = if (compact || editMode) null else activeLabels.firstOrNull()?.let(::friendlyLabel),
                modifier = Modifier.align(Alignment.BottomStart),
                fontSize = if (compact) 10 else 12,
            )
            if (editMode) {
                // Drag indicator + live Expand / Shrink size controls right over the tile
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x4D09090B))
                        .padding(6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xCC09090B))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(Icons.Outlined.DragIndicator, contentDescription = "Drag to reorder", tint = AccentCyan, modifier = Modifier.size(14.dp))
                        Text(tileSize.label, color = TextBright, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val canShrink = tileSize.ordinal > 0
                        val canExpand = tileSize.ordinal < HomeTileSize.entries.lastIndex
                        Surface(
                            onClick = onShrink,
                            enabled = canShrink,
                            color = Color(0xD918181B),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, if (canShrink) TextBright.copy(alpha = 0.5f) else UniFiHairline),
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.CloseFullscreen,
                                    contentDescription = "Make ${camera.label} smaller",
                                    tint = if (canShrink) TextBright else TextMuted.copy(alpha = 0.35f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Surface(
                            onClick = onExpand,
                            enabled = canExpand,
                            color = Color(0xD918181B),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, if (canExpand) AccentCyan else UniFiHairline),
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.OpenInFull,
                                    contentDescription = "Make ${camera.label} bigger",
                                    tint = if (canExpand) AccentCyan else TextMuted.copy(alpha = 0.35f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        // Per-camera controls docked directly underneath the video. What doesn't fit goes under More.
        val actions = buildList {
            if (hasCamLight) add(TileAction(Icons.Outlined.Lightbulb, "Camera light, ${onOffWord(camLightOn).lowercase()}", if (camLightOn == true) WarnAmber else TextBright, if (camLightOn == true) WarnAmber.copy(alpha = 0.18f) else CardDark, haReady, onToggleLight))
            if (hasCamSiren) add(TileAction(Icons.Outlined.Campaign, "Camera siren, ${onOffWord(camSirenOn).lowercase()}", if (camSirenOn == true) AlarmRed else TextBright, if (camSirenOn == true) DestructiveBg else CardDark, haReady, onToggleSiren))
            add(TileAction(Icons.Outlined.History, "Look back", onClick = onScrub))
            add(TileAction(if (camera.hasPtz) Icons.Outlined.OpenWith else Icons.Outlined.Fullscreen, if (camera.hasPtz) "PTZ & Live" else "Full screen", onClick = onFullScreen))
            if (hasTts) add(TileAction(Icons.Outlined.RecordVoiceOver, "Say warning") { ttsMenuOpen = true })
        }
        BoxWithConstraints(Modifier.fillMaxWidth().background(PanelDark).padding(horizontal = 5.dp, vertical = 4.dp)) {
            // Next to Talk, which takes what is left.
            val room = ((maxWidth + 4.dp) / 40.dp).toInt() - 1
            val shown = if (actions.size <= room) actions else actions.take((room - 1).coerceAtLeast(0))
            val rest = actions.drop(shown.size)
            val talkHasLabel = maxWidth - 40.dp * minOf(actions.size, room).coerceAtLeast(0) >= 64.dp
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Surface(
                    onClick = onTalk,
                    color = if (talking) DestructiveBg else CardDark,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, if (talking) AlarmRed else UniFiHairline),
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Icon(
                            if (talking) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                            contentDescription = if (talking) "Stop talking" else "Talk",
                            tint = if (talking) AlarmRed else TextBright,
                            modifier = Modifier.size(16.dp),
                        )
                        if (talkHasLabel) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (talking) "Stop" else "Talk",
                                color = if (talking) AlarmRed else TextBright,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
                shown.forEach { MiniTileIconBtn(it.icon, it.label, it.tint, it.bg, it.enabled, it.onClick) }
                if (rest.isNotEmpty() && room > 0) MiniTileIconBtn(Icons.Outlined.MoreHoriz, "More for ${camera.label}", TextBright, CardDark, true) { moreOpen = true }
            }
            Box(Modifier.align(Alignment.BottomEnd)) {
                DropdownMenu(moreOpen, { moreOpen = false }, containerColor = PanelDark) {
                    rest.forEach { a ->
                        DropdownMenuItem(
                            text = { Text(a.label, color = TextBright, fontSize = 14.sp) },
                            leadingIcon = { Icon(a.icon, contentDescription = null, tint = a.tint, modifier = Modifier.size(18.dp)) },
                            enabled = a.enabled,
                            onClick = { moreOpen = false; a.onClick() },
                        )
                    }
                }
                DropdownMenu(ttsMenuOpen, { ttsMenuOpen = false }, containerColor = PanelDark) {
                    SPEAK_PHRASES.forEach { msg ->
                        DropdownMenuItem(
                            text = { Text(msg, color = TextBright, fontSize = 13.sp) },
                            onClick = { ttsMenuOpen = false; onSpeakTts(msg) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniTileIconBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    bg: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = bg,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, UniFiHairline),
        modifier = Modifier.size(36.dp, 40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = if (enabled) tint else TextMuted.copy(alpha = 0.4f), modifier = Modifier.size(17.dp))
        }
    }
}

@Composable
private fun HomeActionKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    statusText: String,
    statusDot: Color?,
    active: Boolean,
    danger: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val bg = when {
        danger -> DestructiveBg
        active -> AccentCyan
        else -> PanelDark
    }
    val fg = when {
        danger -> TextBright
        active -> PrimaryFg
        else -> TextBright
    }
    val borderColor = when {
        danger -> AlarmRed
        active -> AccentCyan
        else -> UniFiHairline
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = bg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = label, tint = fg, modifier = Modifier.size(19.dp))
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                color = fg,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (statusDot != null) Box(Modifier.size(5.dp).clip(CircleShape).background(statusDot))
                Text(
                    text = statusText,
                    color = if (active && !danger) PrimaryFg.copy(alpha = 0.8f) else TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HomeConsoleConfigDialog(
    site: SiteConfig,
    cameras: List<CameraInfo>,
    onOpenSettings: () -> Unit,
    onSave: (SiteConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var pickedCams by remember(site) {
        mutableStateOf(
            if (site.homeCameras.isNotEmpty()) site.homeCameras
            else cameras.filter { it.isOutdoor }.ifEmpty { cameras.take(4) }.map { it.id }
        )
    }
    var door1Label by remember(site) { mutableStateOf(site.lockEntityLabel.ifBlank { "Front door" }) }
    var door1Entity by remember(site) { mutableStateOf(site.lockEntity) }
    var door2Label by remember(site) { mutableStateOf(site.secondLockEntityLabel.ifBlank { "Entrance door" }) }
    var door2Entity by remember(site) { mutableStateOf(site.secondLockEntity) }
    var alarmsEntity by remember(site) { mutableStateOf(site.alarmsEntity) }
    var floodlightsEntity by remember(site) { mutableStateOf(site.floodlightsEntity) }
    var camLights by remember(site) { mutableStateOf(site.cameraLightEntities) }
    var camSirens by remember(site) { mutableStateOf(site.cameraSirenEntities) }
    var showPerCamHa by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        shape = RoundedCornerShape(12.dp),
        title = { Text("Configure Home console", color = TextBright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Cameras on Home", color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    UniFiFilterPill("Outdoor", false) {
                        pickedCams = cameras.filter { it.isOutdoor }.ifEmpty { cameras }.map { it.id }
                    }
                    UniFiFilterPill("All", false) {
                        pickedCams = cameras.map { it.id }
                    }
                }
                cameras.forEach { cam ->
                    val checked = cam.id in pickedCams
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                pickedCams = if (checked) pickedCams - cam.id else pickedCams + cam.id
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(cam.label, color = if (checked) TextBright else TextMuted, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                        Switch(checked = checked, onCheckedChange = { on ->
                            pickedCams = if (on) (pickedCams + cam.id).distinct() else pickedCams - cam.id
                        })
                    }
                }

                ShDivider()
                Text("Bottom quick keys (Home Assistant)", color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                if (!site.hasHaConfigured()) {
                    Text("Connect Home Assistant in Settings to activate door locks, sirens, and floodlights.", color = WarnAmber, fontSize = 12.sp)
                    ShButton("Open Home Assistant settings", onOpenSettings, Modifier.fillMaxWidth())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShField("Door 1 name", door1Label, { door1Label = it }, Modifier.weight(0.9f), placeholder = "Front door")
                    ShField("Entity", door1Entity, { door1Entity = it }, Modifier.weight(1.3f), placeholder = "lock.front_door")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShField("Door 2 name", door2Label, { door2Label = it }, Modifier.weight(0.9f), placeholder = "Entrance door")
                    ShField("Entity", door2Entity, { door2Entity = it }, Modifier.weight(1.3f), placeholder = "lock.entrance_door")
                }
                ShField("All cameras siren entity", alarmsEntity, { alarmsEntity = it }, placeholder = "switch.all_sirens or siren.outdoor")
                ShField("All cameras floodlights entity", floodlightsEntity, { floodlightsEntity = it }, placeholder = "light.all_floodlights")

                if (pickedCams.isNotEmpty()) {
                    ShDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { showPerCamHa = !showPerCamHa }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Per-camera light & siren (optional)", color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(if (showPerCamHa) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, tint = TextMuted)
                    }
                    if (showPerCamHa) {
                        pickedCams.forEach { camId ->
                            val label = cameras.firstOrNull { it.id == camId }?.label ?: friendlyCameraName(camId)
                            Text(label, color = TextMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ShField(
                                    "Light",
                                    camLights[camId].orEmpty(),
                                    { v -> camLights = if (v.isBlank()) camLights - camId else camLights + (camId to v) },
                                    Modifier.weight(1f),
                                    placeholder = "light.cam",
                                )
                                ShField(
                                    "Siren",
                                    camSirens[camId].orEmpty(),
                                    { v -> camSirens = if (v.isBlank()) camSirens - camId else camSirens + (camId to v) },
                                    Modifier.weight(1f),
                                    placeholder = "siren.cam",
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { ShButton("Cancel", onDismiss) },
        confirmButton = {
            ShButton("Save", {
                onSave(
                    site.copy(
                        homeCameras = pickedCams,
                        lockEntityLabel = door1Label.trim().ifBlank { "Front door" },
                        lockEntity = door1Entity.trim(),
                        secondLockEntityLabel = door2Label.trim().ifBlank { "Entrance door" },
                        secondLockEntity = door2Entity.trim(),
                        alarmsEntity = alarmsEntity.trim(),
                        floodlightsEntity = floodlightsEntity.trim(),
                        cameraLightEntities = camLights.filterValues { it.isNotBlank() }.mapValues { it.value.trim() },
                        cameraSirenEntities = camSirens.filterValues { it.isNotBlank() }.mapValues { it.value.trim() },
                    )
                )
            }, variant = ShVariant.Primary)
        },
    )
}

val SPEAK_PHRASES = listOf("Can I help you?", "Please leave delivery at the door.", "You are being recorded.")

@Composable
fun SettingLine(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(value, color = TextMuted, fontSize = 14.sp)
    }
}
