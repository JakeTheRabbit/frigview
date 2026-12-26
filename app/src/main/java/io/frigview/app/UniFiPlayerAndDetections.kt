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
import androidx.compose.foundation.lazy.items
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
    var showAlertsOnly by remember { mutableStateOf(settings.pendingAlerts.isNotEmpty()) }
    var filterSiteId by remember { mutableStateOf<String?>(null) }

    var searchText by remember { mutableStateOf("") }
    var searchLabel by remember { mutableStateOf<String?>(null) }
    var searchDays by remember { mutableIntStateOf(7) }
    var searchExportAudio by remember { mutableStateOf(true) }
    var searchResults by remember { mutableStateOf<List<FrigateEvent>>(emptyList()) }
    var searchLoading by remember { mutableStateOf(false) }

    var knownAlertTarget by remember { mutableStateOf<PendingAlert?>(null) }
    var knownEventTarget by remember { mutableStateOf<FrigateEvent?>(null) }

    val activeSite = filterSiteId?.let { settings.siteById(it) } ?: settings.activeSite()

    fun runSearch() {
        scope.launch {
            searchLoading = true
            val after = System.currentTimeMillis() / 1000L - searchDays * 86_400L
            val labels = searchLabel?.let { listOf(it) } ?: emptyList()
            val raw = FrigateApi.searchEvents(site = activeSite, labels = labels, afterSec = after, limit = 80)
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

    LaunchedEffect(showAlertsOnly, activeSite.id, searchLabel, searchDays) {
        if (!showAlertsOnly) runSearch()
    }

    val alerts = remember(settings.pendingAlerts, filterSiteId) {
        if (filterSiteId == null) settings.pendingAlerts
        else settings.pendingAlerts.filter { it.siteId == filterSiteId }
    }

    val nowSec = System.currentTimeMillis() / 1000L
    val snoozeRemainingMin = ((settings.notifPrefs.snoozeUntilEpochSec - nowSec) / 60L).coerceAtLeast(0L)

    Column(Modifier.fillMaxSize().background(BgDark)) {
        // 1. UniFi Detections Header + Site Cycle + Snooze Pill
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Detections", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
            if (settings.sites.size > 1) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable {
                        val ids = listOf<String?>(null) + settings.sites.map { it.id }
                        val idx = ids.indexOf(filterSiteId)
                        filterSiteId = ids[(idx + 1) % ids.size]
                    },
                ) {
                    Text(
                        text = filterSiteId?.let { settings.siteById(it)?.name } ?: "All Sites",
                        color = TextBright,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
            Surface(
                color = WarnAmber.copy(alpha = 0.16f),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.4f)),
                modifier = Modifier.clickable {
                    if (snoozeRemainingMin > 0L) onSnooze(0) else onSnooze(60)
                },
            ) {
                Text(
                    text = if (snoozeRemainingMin > 0L) "Snoozed ${snoozeRemainingMin}m ✕" else "Snooze 1h",
                    color = WarnAmber,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }

        // 2. "Find Anything" Search Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = searchText,
                onValueChange = { searchText = it; if (showAlertsOnly && it.isNotBlank()) showAlertsOnly = false },
                placeholder = { Text("Find plate, person, camera, zone…", fontSize = 12.sp, color = TextMuted) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(end = 6.dp)) {
                        Text(
                            text = "${searchDays}d",
                            color = UniFiBlueSoft,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable {
                                searchDays = when (searchDays) { 1 -> 7; 7 -> 30; else -> 1 }
                                showAlertsOnly = false
                            }.padding(horizontal = 4.dp),
                        )
                        IconButton(onClick = { showAlertsOnly = false; runSearch() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go", tint = UniFiBlueSoft, modifier = Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = CardDark,
                    unfocusedContainerColor = CardDark,
                    focusedBorderColor = AccentCyan,
                    unfocusedBorderColor = UniFiHairline,
                ),
                modifier = Modifier.weight(1f),
            )
        }

        // 3. Smart Filter Pills
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item { UniFiFilterPill("All", !showAlertsOnly && searchLabel == null) { showAlertsOnly = false; searchLabel = null } }
            item {
                val label = if (settings.pendingAlerts.isNotEmpty()) "Alerts (${settings.pendingAlerts.size})" else "Alerts"
                UniFiFilterPill(label, showAlertsOnly, badgeRed = settings.pendingAlerts.isNotEmpty()) { showAlertsOnly = true }
            }
            items(listOf("person" to "Person", "car" to "Vehicle", "license_plate" to "Plate", "dog" to "Animal", "package" to "Package")) { (lbl, txt) ->
                UniFiFilterPill(txt, !showAlertsOnly && searchLabel == lbl) { showAlertsOnly = false; searchLabel = lbl }
            }
            item { UniFiFilterPill(if (searchExportAudio) "Audio ON" else "No Audio", searchExportAudio) { searchExportAudio = !searchExportAudio } }
            if (showAlertsOnly && settings.pendingAlerts.isNotEmpty()) {
                item {
                    Surface(color = AlarmRed.copy(alpha = 0.16f), shape = RoundedCornerShape(999.dp), modifier = Modifier.clickable { onDismissAll() }) {
                        Text("Clear All", color = AlarmRed, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                }
            }
        }

        // 4. Clean Obsidian Event / Alert Cards
        if (showAlertsOnly) {
            if (alerts.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = LiveGreen, modifier = Modifier.size(40.dp))
                        Text("All caught up", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text("Tap 'All' above to browse all Frigate detections.", color = TextMuted, fontSize = 12.sp)
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(alerts, key = { it.id }) { alert ->
                        val alertSite = SettingsRepository.siteConfig(alert.siteId)
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF131720)),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, UniFiHairline),
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(88.dp, 58.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(Color.Black)
                                            .clickable { onScrub(alert.siteId, alert.camera, alert.timestampSec - 5) }
                                    ) {
                                        if (!alert.thumbPath.isNullOrBlank() && File(alert.thumbPath).exists()) {
                                            AsyncImage(model = File(alert.thumbPath), contentDescription = alert.kindLabel, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                        }
                                        Text(
                                            text = (alert.siteName.ifBlank { alertSite.name }).uppercase(),
                                            color = Color.White,
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xB8000000)).padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(alert.kindLabel, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${friendlyCameraName(alert.camera)} · ${formatClock(alert.timestampSec)} · ${formatAgo(alert.timestampSec)}", color = TextMuted, fontSize = 11.sp)
                                        if (!alert.description.isNullOrBlank()) Text(alert.description, color = TextMuted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(
                                        onClick = {
                                            val s = (alert.timestampSec - 5).coerceAtLeast(0L)
                                            val e = (alert.endTimeSec ?: (alert.timestampSec + 25)) + 5
                                            scope.launch {
                                                onToast("Exporting clip…")
                                                val r = MediaSaver.saveClipToGallery(context, alertSite, alert.camera, s, e, searchExportAudio)
                                                onToast(if (r.isSuccess) "Saved MP4 to Movies/FrigView" else "Export failed")
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color.White),
                                        shape = RoundedCornerShape(9.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Export", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                    }
                                    FilledTonalButton(
                                        onClick = { knownAlertTarget = alert },
                                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = LiveGreen.copy(alpha = 0.16f), contentColor = LiveGreen),
                                        shape = RoundedCornerShape(9.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) { Text("Mark Known", fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                                    FilledTonalIconButton(
                                        onClick = { onScrub(alert.siteId, alert.camera, alert.timestampSec - 5) },
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0xFF1B212E), contentColor = TextBright),
                                        modifier = Modifier.size(34.dp),
                                    ) { Icon(Icons.Default.PlayArrow, contentDescription = "Scrub", modifier = Modifier.size(18.dp)) }
                                    FilledTonalIconButton(
                                        onClick = { onDismiss(alert.id) },
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0xFF1B212E), contentColor = AlarmRed),
                                        modifier = Modifier.size(34.dp),
                                    ) { Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            if (searchLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = AccentCyan, trackColor = CardDark)
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(searchResults, key = { "${it.siteId}:${it.id}" }) { ev ->
                    val evSite = SettingsRepository.siteConfig(ev.siteId)
                    val durSec = ((ev.endTime ?: (ev.startTime + 15.0)) - ev.startTime).toLong().coerceAtLeast(3L)
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF131720)),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, UniFiHairline),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(
                                    modifier = Modifier
                                        .size(88.dp, 58.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(Color.Black)
                                        .clickable { onScrub(ev.siteId, ev.camera, ev.startTime.toLong() - 3) }
                                ) {
                                    AsyncImage(
                                        model = FrigateApi.thumbnailUrl(evSite, ev.id),
                                        contentDescription = ev.label,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Text(
                                        text = "${durSec}s",
                                        color = Color.White,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xC0000000)).padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                                Column(Modifier.weight(1f)) {
                                    val titleText = buildString {
                                        append(ev.label.replaceFirstChar { it.uppercase() })
                                        if (!ev.subLabel.isNullOrBlank()) append(" · ${ev.subLabel}")
                                        if (!ev.plate.isNullOrBlank()) append(" · ${ev.plate}")
                                    }
                                    Text(titleText, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${friendlyCameraName(ev.camera)} · ${formatClock(ev.startTime.toLong())} · ${evSite.name}", color = TextMuted, fontSize = 11.sp)
                                }
                                IconButton(onClick = { onToggleRetain(ev) { if (it) runSearch() } }, modifier = Modifier.size(32.dp)) {
                                    Icon(
                                        imageVector = if (ev.retainIndefinitely) Icons.Default.Star else Icons.Default.StarBorder,
                                        contentDescription = "Retain",
                                        tint = if (ev.retainIndefinitely) WarnAmber else TextMuted,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(
                                    onClick = {
                                        val s = (ev.startTime.toLong() - 2).coerceAtLeast(0L)
                                        val e = (ev.endTime?.toLong() ?: (ev.startTime.toLong() + 20)) + 2
                                        scope.launch {
                                            val aud = if (searchExportAudio) "with audio" else "no audio"
                                            onToast("Exporting ${ev.label} ($aud)…")
                                            val r = MediaSaver.saveClipToGallery(context, evSite, ev.camera, s, e, searchExportAudio)
                                            onToast(if (r.isSuccess) "Saved MP4 ($aud)" else "Export failed")
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color.White),
                                    shape = RoundedCornerShape(9.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Export", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                }
                                FilledTonalButton(
                                    onClick = { knownEventTarget = ev },
                                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = LiveGreen.copy(alpha = 0.16f), contentColor = LiveGreen),
                                    shape = RoundedCornerShape(9.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text("Mark Known", fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                                FilledTonalIconButton(
                                    onClick = {
                                        val s = (ev.startTime.toLong() - 2).coerceAtLeast(0L)
                                        val e = (ev.endTime?.toLong() ?: (ev.startTime.toLong() + 20)) + 2
                                        scope.launch {
                                            onToast("Preparing share…")
                                            val r = MediaSaver.shareClip(context, evSite, ev.camera, s, e, searchExportAudio)
                                            if (r.isFailure) onToast("Share failed")
                                        }
                                    },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0xFF1B212E), contentColor = TextBright),
                                    modifier = Modifier.size(34.dp),
                                ) { Icon(Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(16.dp)) }
                                FilledTonalIconButton(
                                    onClick = { onDeleteEvent(ev) { if (it) runSearch() } },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0xFF1B212E), contentColor = AlarmRed),
                                    modifier = Modifier.size(34.dp),
                                ) { Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", modifier = Modifier.size(16.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }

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

@Composable
private fun UniFiFilterPill(text: String, selected: Boolean, badgeRed: Boolean = false, onClick: () -> Unit) {
    Surface(
        color = when {
            selected -> AccentCyan.copy(alpha = 0.22f)
            badgeRed -> AlarmRed.copy(alpha = 0.14f)
            else -> CardDark
        },
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            1.dp,
            when {
                selected -> AccentCyan
                badgeRed -> AlarmRed.copy(alpha = 0.45f)
                else -> UniFiHairline
            }
        ),
        modifier = Modifier.clickable { onClick() },
    ) {
        Text(
            text = text,
            color = when {
                selected -> UniFiBlueSoft
                badgeRed -> Color(0xFFF87171)
                else -> TextMuted
            },
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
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

    val openedNearNow = (System.currentTimeMillis() / 1000L - target.centerEpochSec) <= 55L
    var isLiveView by remember(target) { mutableStateOf(openedNearNow) }
    var splitMode by remember { mutableStateOf(false) }
    var useHdLive by remember { mutableStateOf(true) }
    var liveMuted by remember { mutableStateOf(false) }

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
    DisposableEffect(extraSyncPlayers) { onDispose { extraSyncPlayers.forEach { it.second.release() } } }

    var isPlaying by remember { mutableStateOf(true) }
    var speed by remember { mutableStateOf(1f) }
    var positionMs by remember { mutableStateOf(initialSeekMs) }
    var dragging by remember { mutableStateOf(false) }

    var zoomIndex by remember { mutableIntStateOf(0) }
    var zoomCenterOffsetMs by remember { mutableStateOf(initialSeekMs) }

    var exportStartMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportEndMs by remember(target.camera) { mutableStateOf<Long?>(null) }
    var exportIncludeAudio by remember { mutableStateOf(true) }

    var talking by remember(target.camera) { mutableStateOf(false) }
    val talkSession = remember(site.id, target.camera) { TwoWayTalkSession() }
    val activeCamInfo = cameras.firstOrNull { it.id == target.camera }
        ?: CameraInfo(target.camera, friendlyCameraName(target.camera), "${target.camera}_sub", target.camera, true)

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            liveMuted = false
            talking = true
            talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
        } else onToast("Microphone permission required for two-way audio")
    }
    DisposableEffect(talkSession) { onDispose { talkSession.stop() } }

    fun seekAll(targetOffsetMs: Long) {
        isLiveView = false
        val clamped = targetOffsetMs.coerceIn(0L, windowDurationSec * 1000L)
        positionMs = clamped
        vodPlayer.seekTo(clamped)
        extraSyncPlayers.forEach { it.second.seekTo(clamped) }
    }

    fun setAllPlaying(play: Boolean) {
        isLiveView = false
        if (play) { vodPlayer.play(); extraSyncPlayers.forEach { it.second.play() } }
        else { vodPlayer.pause(); extraSyncPlayers.forEach { it.second.pause() } }
    }

    fun setAllSpeed(nextSpeed: Float) {
        isLiveView = false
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

    val currentEpochMs = if (isLiveView) System.currentTimeMillis() else (windowStart * 1000L + positionMs)
    val currentEpochSec = currentEpochMs / 1000L

    val viewSpanMs = SCRUB_ZOOM_SPANS_MS[zoomIndex].first
    val zoomLabel = SCRUB_ZOOM_SPANS_MS[zoomIndex].second
    val windowStartMs = windowStart * 1000L
    val windowEndMs = windowEnd * 1000L
    val viewStartMs = if (zoomIndex == 0) windowStartMs else {
        (windowStartMs + zoomCenterOffsetMs - viewSpanMs / 2L)
            .coerceIn(windowStartMs, (windowEndMs - viewSpanMs).coerceAtLeast(windowStartMs))
    }

    if (isInPipMode) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            LiveCameraPlayer(
                site = site,
                streamName = if (useHdLive) activeCamInfo.mainStream else activeCamInfo.subStream,
                modifier = Modifier.fillMaxSize(),
                mute = liveMuted,
                fillCrop = true,
                reconnectEpoch = reconnectEpoch,
            )
        }
        return
    }

    val scrubControls: @Composable ColumnScope.() -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Timeline Zoom", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable {
                        if (zoomIndex > 0) { zoomCenterOffsetMs = positionMs; zoomIndex-- }
                    },
                ) { Text(" − ", color = TextBright, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)) }

                Surface(
                    color = AccentCyan,
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier.clickable {
                        zoomCenterOffsetMs = positionMs
                        zoomIndex = (zoomIndex + 1) % SCRUB_ZOOM_SPANS_MS.size
                    },
                ) { Text(zoomLabel, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) }

                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable {
                        if (zoomIndex < SCRUB_ZOOM_SPANS_MS.lastIndex) { zoomCenterOffsetMs = positionMs; zoomIndex++ }
                    },
                ) { Text(" + ", color = TextBright, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)) }

                Surface(
                    color = if (exportIncludeAudio) CardDark else AlarmRed.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, if (exportIncludeAudio) UniFiHairline else AlarmRed.copy(alpha = 0.45f)),
                    modifier = Modifier.clickable { exportIncludeAudio = !exportIncludeAudio },
                ) {
                    Text(
                        text = if (exportIncludeAudio) "Audio ON" else "No Audio",
                        color = if (exportIncludeAudio) TextBright else WarnAmber,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }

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
                seekAll((epochMs - windowStartMs).coerceIn(0L, windowDurationSec * 1000L))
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
                if (factor > 1.08f && zoomIndex < SCRUB_ZOOM_SPANS_MS.lastIndex) { zoomCenterOffsetMs = positionMs; zoomIndex++ }
                else if (factor < 0.92f && zoomIndex > 0) { zoomCenterOffsetMs = positionMs; zoomIndex-- }
            },
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            UniFiCtrlBtn("‹ 1f", Modifier.weight(1f)) { setAllPlaying(false); seekAll(positionMs - 66L) }
            UniFiCtrlBtn("-10s", Modifier.weight(1f)) { seekAll(positionMs - 10_000L) }
            Surface(
                color = AccentCyan,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1.2f).height(34.dp).clickable { setAllPlaying(!vodPlayer.isPlaying) },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (!isLiveView && isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            UniFiCtrlBtn("+10s", Modifier.weight(1f)) { seekAll(positionMs + 10_000L) }
            UniFiCtrlBtn("1f ›", Modifier.weight(1f)) { setAllPlaying(false); seekAll(positionMs + 66L) }
            val spdTxt = if (speed < 1f) "${speed}x" else "${speed.toInt()}x"
            UniFiCtrlBtn(spdTxt, Modifier.weight(1f), textColor = WarnAmber) {
                setAllSpeed(when (speed) { 0.25f -> 0.5f; 0.5f -> 1f; 1f -> 2f; 2f -> 4f; else -> 0.25f })
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                color = LiveGreen.copy(alpha = 0.16f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, LiveGreen.copy(alpha = 0.45f)),
                modifier = Modifier.weight(1f).clickable {
                    exportStartMs = currentEpochMs
                    if (exportEndMs != null && exportEndMs!! <= currentEpochMs) exportEndMs = (currentEpochMs + 30_000L).coerceAtMost(windowEndMs)
                    onToast("Start: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
            ) {
                Text(
                    text = exportStartMs?.let { "Start ${formatPreciseTime(it, zoomIndex >= 4)}" } ?: "Start Here",
                    color = LiveGreen,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp),
                    maxLines = 1,
                )
            }
            Surface(
                color = WarnAmber.copy(alpha = 0.16f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.45f)),
                modifier = Modifier.weight(1f).clickable {
                    exportEndMs = currentEpochMs
                    if (exportStartMs != null && exportStartMs!! >= currentEpochMs) exportStartMs = (currentEpochMs - 30_000L).coerceAtLeast(windowStartMs)
                    onToast("End: ${formatPreciseTime(currentEpochMs, zoomIndex >= 4)}")
                },
            ) {
                Text(
                    text = exportEndMs?.let { "End ${formatPreciseTime(it, zoomIndex >= 4)}" } ?: "Finish Here",
                    color = WarnAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp),
                    maxLines = 1,
                )
            }
            if (exportStartMs != null || exportEndMs != null) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, UniFiHairline),
                    modifier = Modifier.clickable { exportStartMs = null; exportEndMs = null },
                ) { Text("✕", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) }
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(windowEvents.take(10), key = { it.id }) { ev ->
                val evStartMs = ((ev.startTime - 2.0) * 1000.0).toLong().coerceIn(windowStartMs, windowEndMs)
                val evEndMs = (((ev.endTime ?: (ev.startTime + 15.0)) + 2.0) * 1000.0).toLong().coerceIn(evStartMs + 2000L, windowEndMs)
                val dur = ((evEndMs - evStartMs) / 1000L).coerceAtLeast(2)
                UniFiFilterPill("${ev.label.replaceFirstChar { it.uppercase() }} ${formatClock(ev.startTime.toLong())} (${dur}s)", exportStartMs == evStartMs && exportEndMs == evEndMs) {
                    exportStartMs = evStartMs; exportEndMs = evEndMs
                    zoomCenterOffsetMs = evStartMs - windowStartMs
                    seekAll(evStartMs - windowStartMs)
                    onToast("Selected ${ev.label} (${dur}s) — tap Export or drag IN/OUT")
                }
            }
            item { UniFiFilterPill("← 1h", false) { isLiveView = false; windowStart -= 3600L; zoomIndex = 0 } }
            item { UniFiFilterPill("1h →", false) { isLiveView = false; windowStart += 3600L; zoomIndex = 0 } }
            items((0..4).toList()) { d ->
                val lbl = when (d) { 0 -> "Today"; 1 -> "Yesterday"; else -> "-${d}d" }
                UniFiFilterPill(lbl, false) { isLiveView = false; windowStart = (System.currentTimeMillis() / 1000L - d * 86_400L) - 3600L; zoomIndex = 0 }
            }
            items(cameras.filter { it.isOutdoor }.ifEmpty { cameras }) { c ->
                UniFiFilterPill(c.label, c.id == target.camera) { onSelectCamera(c.id) }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    if (talking) {
                        talkSession.stop(); talking = false; onToast("Two-way talk stopped")
                    } else {
                        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (hasPerm) {
                            liveMuted = false; talking = true
                            talkSession.start(scope, site, activeCamInfo, onToast) { talking = false }
                        } else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (talking) AlarmRed else AccentCyan,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 14.dp),
                modifier = Modifier.weight(1.25f),
            ) {
                Icon(if (talking) Icons.Default.Mic else Icons.Default.MicNone, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (talking) "Talking… Tap to Stop" else "Talk to Camera", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }

            Surface(
                color = Color(0xFF1A202D),
                shape = RoundedCornerShape(999.dp),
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
                Row(modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                    Text("Export MP4", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                }
            }

            Surface(
                color = Color(0xFF1A202D),
                shape = CircleShape,
                border = BorderStroke(1.dp, UniFiHairline),
                modifier = Modifier.size(38.dp).clickable {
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
                    Icon(Icons.Default.Share, contentDescription = "Share Clip", tint = TextBright, modifier = Modifier.size(16.dp))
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
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(0.55f).background(Color.Black)) {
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
                    }
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.fillMaxWidth().weight(0.45f).background(Color.Black)) {
                        ZoomableBox(modifier = Modifier.fillMaxSize()) {
                            LiveCameraPlayer(
                                site = site,
                                streamName = activeCamInfo.subStream,
                                modifier = Modifier.fillMaxSize(),
                                mute = true,
                                fillCrop = false,
                                reconnectEpoch = reconnectEpoch,
                            )
                        }
                    }
                }
            }
            isLiveView -> {
                ZoomableBox(modifier = Modifier.fillMaxSize()) {
                    LiveCameraPlayer(
                        site = site,
                        streamName = if (useHdLive) activeCamInfo.mainStream else activeCamInfo.subStream,
                        modifier = Modifier.fillMaxSize(),
                        mute = liveMuted,
                        fillCrop = false,
                        reconnectEpoch = reconnectEpoch,
                    )
                }
            }
            else -> {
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
            }
        }

        Row(
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(UniFiGlass)
                    .border(1.dp, UniFiHairline, RoundedCornerShape(999.dp))
                    .clickable { onClose() }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(14.dp))
                Text(activeCamInfo.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (isLiveView) AccentCyan else AlarmRed.copy(alpha = 0.88f))
                    .clickable {
                        isLiveView = !isLiveView
                        if (isLiveView) { multiCamSync = false; splitMode = false }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White))
                Text(if (isLiveView) "LIVE" else "REC · Go LIVE", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatPreciseTime(currentEpochMs, zoomIndex >= 4),
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(UniFiGlass)
                    .border(1.dp, UniFiHairline, RoundedCornerShape(999.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                VideoGlassPill(if (useHdLive) "HD" else "SUB", useHdLive) { useHdLive = !useHdLive }
                VideoGlassPill("PiP", false) { onEnterPip() }
                VideoGlassPill("Sync", multiCamSync) { multiCamSync = !multiCamSync; if (multiCamSync) { isLiveView = false; splitMode = false } }
                VideoGlassPill("Split", splitMode) { splitMode = !splitMode; if (splitMode) { isLiveView = false; multiCamSync = false } }
                if (activeCamInfo.hasPtz) {
                    VideoGlassPill("PTZ", false) { onOpenFullScreen(target.camera) }
                }
            }
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black), content = videoPane)
            Column(
                modifier = Modifier.width(320.dp).fillMaxHeight().background(Color(0xFF0D1016)).verticalScroll(rememberScrollState()).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                content = scrubControls,
            )
        }
    } else {
        Column(
            modifier = Modifier.fillMaxSize().background(BgDark).statusBarsPadding().navigationBarsPadding()
        ) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), content = videoPane)
            Column(
                modifier = Modifier.fillMaxWidth().background(Color(0xFF0D1016)).border(BorderStroke(1.dp, UniFiHairline)).padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                content = scrubControls,
            )
        }
    }
}

@Composable
private fun VideoGlassPill(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) AccentCyan else UniFiGlass)
            .border(1.dp, if (active) AccentCyan else UniFiHairline, RoundedCornerShape(999.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun UniFiCtrlBtn(text: String, modifier: Modifier = Modifier, textColor: Color = TextBright, onClick: () -> Unit) {
    Surface(
        color = Color(0xFF171C26),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, UniFiHairline),
        modifier = modifier.height(34.dp).clickable { onClick() },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text = text, color = textColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
