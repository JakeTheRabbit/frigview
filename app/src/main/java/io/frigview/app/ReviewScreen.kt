package io.frigview.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ReviewScreen(
    settings: AppSettings,
    cameras: List<CameraInfo>,
    onScrub: (String, String, Long) -> Unit,
    onMarkKnownAlert: (PendingAlert, String, String?, Boolean, Boolean) -> Unit,
    onMarkKnownEvent: (FrigateEvent, String, String?, Boolean, Boolean) -> Unit,
    onToggleRetain: (FrigateEvent, (Boolean) -> Unit) -> Unit,
    onDeleteEvent: (FrigateEvent, (Boolean) -> Unit) -> Unit,
    onSnooze: (Int) -> Unit,
    onSilenceCamera: (String, String, Int) -> Unit,
    onDismiss: (String) -> Unit,
    onDismissAll: () -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val site = settings.activeSite()
    val allSiteAlerts = remember(settings.pendingAlerts, site.id) {
        settings.pendingAlerts.filter { it.siteId == site.id }
    }
    var page by remember(site.id) { mutableIntStateOf(if (allSiteAlerts.isEmpty()) 1 else 0) }

    var selectedCamera by remember(site.id) { mutableStateOf<String?>(null) }
    var selectedArea by remember(site.id) { mutableStateOf<ReviewAreaOption?>(null) }
    var cameraMenuOpen by remember { mutableStateOf(false) }
    var areaMenuOpen by remember { mutableStateOf(false) }

    val areaOptions = remember(cameras) { reviewAreaOptions(cameras) }
    if (selectedCamera != null && cameras.isNotEmpty() && cameras.none { it.id == selectedCamera }) {
        selectedCamera = null
    }
    if (selectedArea != null && selectedArea !in areaOptions) {
        selectedArea = null
    }
    val alerts = remember(allSiteAlerts, cameras, selectedCamera, selectedArea) {
        filterAlertsByCameraAndArea(allSiteAlerts, cameras, selectedCamera, selectedArea)
    }

    var text by remember(site.id) { mutableStateOf("") }
    var query by remember(site.id) { mutableStateOf("") }
    var kind by remember { mutableStateOf(EventKind.ANYTHING) }
    var days by remember { mutableIntStateOf(7) }
    var reload by remember { mutableIntStateOf(0) }
    var found by remember(site.id) { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    var loading by remember(site.id) { mutableStateOf(false) }
    var lookedBackTo by remember(site.id) { mutableStateOf<Long?>(null) }
    // Back to 0 with every other filter, so a new search starts from now.
    var further by remember(page, site.id, kind, days, query, reload, selectedCamera, selectedArea, cameras) { mutableIntStateOf(0) }

    var withSound by remember { mutableStateOf(true) }
    var knownAlert by remember { mutableStateOf<PendingAlert?>(null) }
    var knownEvent by remember { mutableStateOf<FrigateEvent?>(null) }
    var deleting by remember { mutableStateOf<FrigateEvent?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var silencing by remember { mutableStateOf<PendingAlert?>(null) }

    // Keyed, so changing a filter or switching sites cancels the older search instead of racing it.
    LaunchedEffect(page, site.id, kind, days, query, reload, selectedCamera, selectedArea, cameras, further) {
        if (page != 1) return@LaunchedEffect
        val from = if (further > 0) lookedBackTo else null
        if (from == null) lookedBackTo = null
        val resolved = resolveEventQueryFilters(cameras, selectedCamera, selectedArea)
        if (resolved == null) {
            found = emptyList()
            loading = false
            return@LaunchedEffect
        }
        loading = true
        val after = System.currentTimeMillis() / 1000L - days * 86_400L
        val result = searchBack(query.trim(), from, kind) { before, limit ->
            FrigateApi.searchEventsOrNull(
                site = site,
                cameras = resolved.first,
                labels = kind.labels,
                zones = resolved.second,
                afterSec = after,
                beforeSec = before,
                limit = limit,
            )
        }
        if (from != null && result == null) {
            onToast("Can't reach ${site.name}")
        } else {
            found = (if (from == null) emptyList() else found).plus(result?.found.orEmpty()).distinctBy { it.id }
            lookedBackTo = result?.lookedBackTo
        }
        loading = false
    }

    fun clip(s: SiteConfig, camera: String, start: Long, end: Long?, share: Boolean) {
        val from = (start - 3).coerceAtLeast(0L)
        val to = (end ?: (start + 20)) + 3
        scope.launch {
            onToast(if (share) "Getting the clip ready" else "Saving clip")
            val said = if (share) MediaSaver.shareClip(context, s, camera, from, to, withSound)
            else MediaSaver.saveClipToGallery(context, s, camera, from, to, withSound)
            said?.let(onToast)
        }
    }

    Column(Modifier.fillMaxSize().background(BgDark)) {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShTabs(listOf(if (allSiteAlerts.isEmpty()) "Alerts" else "Alerts  ${allSiteAlerts.size}", "Everything"), page, Modifier.weight(1f)) { page = it }
            if (page == 0 && allSiteAlerts.isNotEmpty()) {
                ShIconButton(Icons.Outlined.DoneAll, "Clear all ${site.name} alerts", { clearing = true })
            }
            val left = ((settings.notifPrefs.snoozeUntilEpochSec - System.currentTimeMillis() / 1000L) / 60L).coerceAtLeast(0L)
            ShButton(
                if (left > 0) "Muted ${left}m" else "Mute 1h",
                { onSnooze(if (left > 0) 0 else 60) },
                variant = if (left > 0) ShVariant.Primary else ShVariant.Outline,
                icon = Icons.Outlined.NotificationsPaused,
            )
        }

        // Camera & Area filter bar (applies to both Alerts and Everything)
        if (cameras.isNotEmpty() || areaOptions.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (cameras.isNotEmpty()) {
                    item {
                        val camLabel = selectedCamera?.let { id ->
                            cameras.firstOrNull { it.id == id }?.label ?: friendlyCameraName(id)
                        } ?: "All cameras"
                        Box {
                            UniFiFilterPill("$camLabel ▾", selectedCamera != null) { cameraMenuOpen = true }
                            DropdownMenu(cameraMenuOpen, { cameraMenuOpen = false }, containerColor = PanelDark) {
                                DropdownMenuItem(
                                    text = { Text("All cameras", color = if (selectedCamera == null) LiveGreen else TextBright, fontSize = 14.sp) },
                                    onClick = { selectedCamera = null; cameraMenuOpen = false },
                                )
                                cameras.forEach { cam ->
                                    DropdownMenuItem(
                                        text = { Text(cam.label, color = if (selectedCamera == cam.id) LiveGreen else TextBright, fontSize = 14.sp) },
                                        onClick = { selectedCamera = cam.id; cameraMenuOpen = false },
                                    )
                                }
                            }
                        }
                    }
                }
                if (areaOptions.isNotEmpty()) {
                    item {
                        Box {
                            UniFiFilterPill("${selectedArea?.label ?: "All areas"} ▾", selectedArea != null) { areaMenuOpen = true }
                            DropdownMenu(areaMenuOpen, { areaMenuOpen = false }, containerColor = PanelDark) {
                                DropdownMenuItem(
                                    text = { Text("All areas", color = if (selectedArea == null) LiveGreen else TextBright, fontSize = 14.sp) },
                                    onClick = { selectedArea = null; areaMenuOpen = false },
                                )
                                areaOptions.forEach { opt ->
                                    DropdownMenuItem(
                                        text = { Text(opt.label, color = if (selectedArea == opt) LiveGreen else TextBright, fontSize = 14.sp) },
                                        onClick = { selectedArea = opt; areaMenuOpen = false },
                                    )
                                }
                            }
                        }
                    }
                }
                if (selectedCamera != null || selectedArea != null) {
                    item {
                        UniFiFilterPill("Clear ✕", false) {
                            selectedCamera = null
                            selectedArea = null
                        }
                    }
                }
            }
        }

        if (page == 1) {
            ShField(
                label = null,
                value = text,
                onValueChange = { text = it; if (it.isBlank()) query = "" },
                placeholder = "Plate, name, camera or zone",
                leadingIcon = Icons.Outlined.Search,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { query = text; defaultKeyboardAction(ImeAction.Done) }),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    UniFiFilterPill(if (days == 1) "Last day" else "Last $days days", false) {
                        days = when (days) { 1 -> 7; 7 -> 30; else -> 1 }
                    }
                }
                items(EventKind.entries) { k -> UniFiFilterPill(k.title, kind == k) { kind = k } }
            }
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentCyan, trackColor = CardDark)
            }
        }

        if (page == 0 && alerts.isEmpty()) {
            if (allSiteAlerts.isNotEmpty() && (selectedCamera != null || selectedArea != null)) {
                EmptyState(Icons.Outlined.FilterAlt, "No alerts match this filter", "There are ${allSiteAlerts.size} alerts on other cameras or areas at ${site.name}.") {
                    ShButton("Clear filters", { selectedCamera = null; selectedArea = null }, variant = ShVariant.Primary)
                }
            } else {
                EmptyState(Icons.Outlined.CheckCircle, "All caught up at ${site.name}", "New ${site.name} alerts appear here. Swipe any alert left or right to dismiss it.")
            }
        } else if (page == 0) {
            LazyColumn(
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                items(alerts, key = { it.id }) { a ->
                    val s = SettingsRepository.siteConfig(a.siteId)
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value == SwipeToDismissBoxValue.StartToEnd || value == SwipeToDismissBoxValue.EndToStart) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onDismiss(a.id)
                                true
                            } else false
                        },
                    )
                    SwipeToDismissBox(
                        state = dismissState,
                        modifier = Modifier.animateItem(),
                        backgroundContent = {
                            val align = if (dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(DestructiveBg)
                                    .border(1.dp, AlarmRed.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 20.dp),
                                contentAlignment = align,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Outlined.Done, contentDescription = "Dismiss", tint = TextBright, modifier = Modifier.size(18.dp))
                                    Text("Dismiss", color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        },
                    ) {
                        SwipeAlertCard(
                            image = a.thumbPath?.let(::File)?.takeIf { it.exists() },
                            title = a.kindLabel,
                            camera = friendlyCameraName(a.camera),
                            startSec = a.timestampSec,
                            description = a.description,
                            onPlay = { onScrub(a.siteId, a.camera, a.timestampSec - 5) },
                            onMarkKnown = { knownAlert = a },
                        ) { close ->
                            MenuItem("Silence this camera", Icons.Outlined.NotificationsPaused) { close(); silencing = a }
                            MenuItem("Save clip", Icons.Outlined.Download) { close(); clip(s, a.camera, a.timestampSec, a.endTimeSec, false) }
                            MenuItem("Share clip", Icons.Outlined.Share) { close(); clip(s, a.camera, a.timestampSec, a.endTimeSec, true) }
                            SoundItem(withSound) { withSound = it }
                            MenuItem("Dismiss", Icons.Outlined.Done) { close(); onDismiss(a.id) }
                        }
                    }
                }
            }
        } else if (found.isEmpty() && !loading && lookedBackTo != null) {
            EmptyState(Icons.Outlined.Search, "Nothing found since ${formatDayClock(lookedBackTo ?: 0L)}", "There are older events that haven't been searched yet.") {
                ShButton("Look further back", { further++ }, variant = ShVariant.Primary)
            }
        } else if (found.isEmpty() && !loading) {
            EmptyState(Icons.Outlined.Search, "Nothing found", "Try more days or a different filter. If that's a surprise, check that ${site.name} is connected.")
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(300.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                items(found, key = { "${it.siteId}:${it.id}" }) { ev ->
                    val start = ev.startTime.toLong()
                    EventCard(
                        image = FrigateApi.thumbnailUrl(site, ev.id),
                        title = listOfNotNull(friendlyLabel(ev.label), ev.subLabel, ev.plate).distinct().joinToString(", "),
                        where = friendlyCameraName(ev.camera),
                        startSec = start,
                        description = ev.description,
                        badge = ev.endTime?.let { "${(it - ev.startTime).toLong().coerceAtLeast(1)} s" },
                        kept = ev.retainIndefinitely,
                        onPlay = { onScrub(ev.siteId, ev.camera, start - 3) },
                        second = "Save clip" to { clip(site, ev.camera, start, ev.endTime?.toLong(), false) },
                    ) { close ->
                        if (ev.label == "person" || ev.label in setOf("car", "truck", "motorcycle")) {
                            MenuItem("I know this one", Icons.Outlined.PersonAdd) { close(); knownEvent = ev }
                        }
                        MenuItem("Share clip", Icons.Outlined.Share) { close(); clip(site, ev.camera, start, ev.endTime?.toLong(), true) }
                        MenuItem(if (ev.retainIndefinitely) "Stop keeping" else "Keep forever", Icons.Outlined.StarBorder) {
                            close(); onToggleRetain(ev) { if (it) reload++ }
                        }
                        SoundItem(withSound) { withSound = it }
                        MenuItem("Delete", Icons.Outlined.Delete, danger = true) { close(); deleting = ev }
                    }
                }
                lookedBackTo?.let { back ->
                    item(key = "further", span = { GridItemSpan(maxLineSpan) }) {
                        ShButton("Showing back to ${formatDayClock(back)}. Look further", { further++ }, Modifier.fillMaxWidth(), enabled = !loading)
                    }
                }
            }
        }
    }

    if (clearing) {
        ConfirmDialog(
            "Clear ${site.name} alerts?",
            "This dismisses ${allSiteAlerts.size} alerts for ${site.name}. Other sites and Frigate recordings aren't touched.",
            "Clear all",
            onDismiss = { clearing = false },
            onConfirm = onDismissAll,
        )
    }
    deleting?.let { ev ->
        ConfirmDialog(
            title = "Delete this from Frigate?",
            text = "${friendlyLabel(ev.label)} at ${friendlyCameraName(ev.camera)}, ${formatDayClock(ev.startTime.toLong())}. This can't be undone.",
            confirm = "Delete",
            destructive = true,
            onDismiss = { deleting = null },
            onConfirm = { onDeleteEvent(ev) { if (it) reload++ } },
        )
    }
    silencing?.let { a ->
        SilenceCameraDialog(friendlyCameraName(a.camera), settings.notifPrefs.snoozedCameras["${a.siteId}:${a.camera}"], { silencing = null }) {
            onSilenceCamera(a.siteId, a.camera, it)
        }
    }
    knownAlert?.let { a ->
        MarkKnownEntityDialog(
            isPerson = a.isPerson,
            defaultLabel = "",
            defaultPlate = a.plate,
            thumbModel = a.thumbPath?.let(::File)?.takeIf { it.exists() },
            canIgnoreSpot = a.boxNorm != null,
            onDismiss = { knownAlert = null },
            onConfirm = { name, plate, notify, spot -> onMarkKnownAlert(a, name, plate, notify, spot); knownAlert = null },
        )
    }
    knownEvent?.let { ev ->
        MarkKnownEntityDialog(
            isPerson = ev.label == "person",
            defaultLabel = ev.subLabel.orEmpty(),
            defaultPlate = ev.plate,
            thumbModel = FrigateApi.thumbnailUrl(site, ev.id),
            canIgnoreSpot = ev.boxNorm != null,
            onDismiss = { knownEvent = null },
            onConfirm = { name, plate, notify, spot -> onMarkKnownEvent(ev, name, plate, notify, spot); knownEvent = null },
        )
    }
}

/** Compact swipeable alert card: tap anywhere to jump into scrub, or swipe left/right to dismiss. */
@Composable
private fun SwipeAlertCard(
    image: Any?,
    title: String,
    camera: String,
    startSec: Long,
    description: String?,
    onPlay: () -> Unit,
    onMarkKnown: () -> Unit,
    menu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelDark)
            .border(1.dp, UniFiHairline, RoundedCornerShape(12.dp))
            .clickable { onPlay() }
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(104.dp, 72.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(CardDark),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                AsyncImage(model = image, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Outlined.Videocam, contentDescription = null, tint = TextMuted, modifier = Modifier.size(22.dp))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(formatAgo(startSec), color = TextMuted, fontSize = 11.5.sp)
            }
            Text("$camera · ${formatClock(startSec)}", color = TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!description.isNullOrBlank()) {
                Text(description, color = TextMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onPlay,
                    shape = RoundedCornerShape(6.dp),
                    color = AccentCyan,
                    contentColor = PrimaryFg,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(14.dp))
                        Text("Scrub", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Surface(
                    onClick = onMarkKnown,
                    shape = RoundedCornerShape(6.dp),
                    color = CardDark,
                    contentColor = TextBright,
                    border = androidx.compose.foundation.BorderStroke(1.dp, UniFiHairline),
                ) {
                    Text("Known", fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp))
                }
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton(onClick = { open = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Outlined.MoreHoriz, contentDescription = "More", tint = TextMuted, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(open, { open = false }, containerColor = PanelDark) { menu { open = false } }
                }
            }
        }
    }
}

@Composable
private fun EventCard(
    image: Any?,
    title: String,
    where: String,
    startSec: Long,
    description: String?,
    badge: String?,
    onPlay: () -> Unit,
    second: Pair<String, () -> Unit>,
    kept: Boolean = false,
    menu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    ShCard(padding = PaddingValues(0.dp), spacing = 0) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(CardDark).clickable { onPlay() }) {
            if (image != null) AsyncImage(model = image, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (badge != null) PictureTag(badge, Modifier.align(Alignment.BottomEnd).padding(10.dp))
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (kept) Icon(Icons.Filled.Star, contentDescription = "Kept", tint = WarnAmber, modifier = Modifier.size(16.dp))
                    Text(title, color = TextBright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(formatAgo(startSec), color = TextMuted, fontSize = 13.sp)
                }
                Text("$where, ${formatDayClock(startSec)}", color = TextMuted, fontSize = 13.sp)
                if (!description.isNullOrBlank()) Text(description, color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShButton("Play", onPlay, Modifier.weight(1f), ShVariant.Primary, Icons.Outlined.PlayArrow)
                ShButton(second.first, second.second, Modifier.weight(1.3f))
                Box {
                    ShIconButton(Icons.Outlined.MoreHoriz, "More", { open = true })
                    DropdownMenu(open, { open = false }, containerColor = PanelDark) { menu { open = false } }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) AlarmRed else TextBright
    DropdownMenuItem(
        text = { Text(text, color = color, fontSize = 14.sp) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp)) },
        onClick = onClick,
    )
}

@Composable
private fun SoundItem(on: Boolean, onChange: (Boolean) -> Unit) =
    MenuItem(if (on) "Clips have sound" else "Clips are silent", if (on) Icons.Outlined.MusicNote else Icons.Outlined.MusicOff) { onChange(!on) }
