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
        // 1. Passive Read-Only Top Status Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (showAlertsOnly) "Alerts · ${filterSiteId?.let { settings.siteById(it)?.name } ?: "All Sites"}" else "Detections · ${activeSite.name}",
                color = TextBright,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
            )
            Text(
                text = if (showAlertsOnly) "${alerts.size} unread" else "${searchResults.size} found · ${searchDays}d",
                color = UniFiBlueSoft,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // 2. Scrollable Event / Alert Cards
        if (showAlertsOnly) {
            if (alerts.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = LiveGreen, modifier = Modifier.size(40.dp))
                        Text("All caught up", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text("Tap 'All' below to browse all Frigate detections.", color = TextMuted, fontSize = 12.sp)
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
                            colors = CardDefaults.cardColors(containerColor = PanelDark),
                            shape = RoundedCornerShape(10.dp),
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
                                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = PrimaryFg),
                                        shape = RoundedCornerShape(7.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Export", fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                                    }
                                    OutlinedButton(
                                        onClick = { knownAlertTarget = alert },
                                        colors = ButtonDefaults.outlinedButtonColors(containerColor = CardDark, contentColor = TextBright),
                                        border = BorderStroke(1.dp, UniFiHairline),
                                        shape = RoundedCornerShape(7.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) { Text("Mark Known", fontWeight = FontWeight.Medium, fontSize = 11.sp) }
                                    FilledTonalIconButton(
                                        onClick = { onScrub(alert.siteId, alert.camera, alert.timestampSec - 5) },
                                        shape = RoundedCornerShape(7.dp),
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = CardDark, contentColor = TextBright),
                                        modifier = Modifier.size(34.dp).border(1.dp, UniFiHairline, RoundedCornerShape(7.dp)),
                                    ) { Icon(Icons.Default.PlayArrow, contentDescription = "Scrub", modifier = Modifier.size(18.dp)) }
                                    FilledTonalIconButton(
                                        onClick = { onDismiss(alert.id) },
                                        shape = RoundedCornerShape(7.dp),
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = CardDark, contentColor = AlarmRed),
                                        modifier = Modifier.size(34.dp).border(1.dp, UniFiHairline, RoundedCornerShape(7.dp)),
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
                        colors = CardDefaults.cardColors(containerColor = PanelDark),
                        shape = RoundedCornerShape(10.dp),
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
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = PrimaryFg),
                                    shape = RoundedCornerShape(7.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Export", fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = { knownEventTarget = ev },
                                    colors = ButtonDefaults.outlinedButtonColors(containerColor = CardDark, contentColor = TextBright),
                                    border = BorderStroke(1.dp, UniFiHairline),
                                    shape = RoundedCornerShape(7.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text("Mark Known", fontWeight = FontWeight.Medium, fontSize = 11.sp) }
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
                                    shape = RoundedCornerShape(7.dp),
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = CardDark, contentColor = TextBright),
                                    modifier = Modifier.size(34.dp).border(1.dp, UniFiHairline, RoundedCornerShape(7.dp)),
                                ) { Icon(Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(16.dp)) }
                                FilledTonalIconButton(
                                    onClick = { onDeleteEvent(ev) { if (it) runSearch() } },
                                    shape = RoundedCornerShape(7.dp),
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = CardDark, contentColor = AlarmRed),
                                    modifier = Modifier.size(34.dp).border(1.dp, UniFiHairline, RoundedCornerShape(7.dp)),
                                ) { Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", modifier = Modifier.size(16.dp)) }
                            }
                        }
                    }
                }
            }
        }

        // 3. shadcn Bottom-Docked Thumb Filters + Search Input
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(PanelDark)
                .border(BorderStroke(1.dp, UniFiHairline))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { UniFiFilterPill("All", !showAlertsOnly && searchLabel == null) { showAlertsOnly = false; searchLabel = null } }
                item {
                    val label = if (settings.pendingAlerts.isNotEmpty()) "Alerts (${settings.pendingAlerts.size})" else "Alerts"
                    UniFiFilterPill(label, showAlertsOnly, badgeRed = settings.pendingAlerts.isNotEmpty()) { showAlertsOnly = true }
                }
                items(listOf("person" to "Person", "car" to "Vehicle", "license_plate" to "Plate", "dog" to "Animal", "package" to "Package")) { (lbl, txt) ->
                    UniFiFilterPill(txt, !showAlertsOnly && searchLabel == lbl) { showAlertsOnly = false; searchLabel = lbl }
                }
                item { UniFiFilterPill(if (searchExportAudio) "Audio ON" else "No Audio", searchExportAudio) { searchExportAudio = !searchExportAudio } }
                item {
                    Surface(
                        color = if (snoozeRemainingMin > 0L) WarnAmber.copy(alpha = 0.2f) else CardDark,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, if (snoozeRemainingMin > 0L) WarnAmber else UniFiHairline),
                        modifier = Modifier.clickable {
                            if (snoozeRemainingMin > 0L) onSnooze(0) else onSnooze(60)
                        },
                    ) {
                        Text(
                            text = if (snoozeRemainingMin > 0L) "Snoozed ${snoozeRemainingMin}m ✕" else "Snooze 1h",
                            color = WarnAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                if (showAlertsOnly && settings.pendingAlerts.isNotEmpty()) {
                    item {
                        Surface(
                            color = DestructiveBg,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, AlarmRed.copy(alpha = 0.5f)),
                            modifier = Modifier.clickable { onDismissAll() },
                        ) {
                            Text("Clear All", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                        }
                    }
                }
            }

            OutlinedTextField(
                value = searchText,
                onValueChange = { searchText = it; if (showAlertsOnly && it.isNotBlank()) showAlertsOnly = false },
                placeholder = { Text("Find plate, person, camera, zone…", fontSize = 12.sp, color = TextMuted) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(end = 6.dp)) {
                        Text(
                            text = "${searchDays}d",
                            color = TextBright,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable {
                                searchDays = when (searchDays) { 1 -> 7; 7 -> 30; else -> 1 }
                                showAlertsOnly = false
                            }.padding(horizontal = 4.dp),
                        )
                        IconButton(onClick = { showAlertsOnly = false; runSearch() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go", tint = TextBright, modifier = Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = BgDark,
                    unfocusedContainerColor = BgDark,
                    focusedBorderColor = AccentCyan,
                    unfocusedBorderColor = UniFiHairline,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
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
fun UniFiFilterPill(text: String, selected: Boolean, badgeRed: Boolean = false, onClick: () -> Unit) {
    Surface(
        color = when {
            selected -> AccentCyan
            badgeRed -> DestructiveBg
            else -> CardDark
        },
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(
            1.dp,
            when {
                selected -> AccentCyan
                badgeRed -> AlarmRed.copy(alpha = 0.55f)
                else -> UniFiHairline
            }
        ),
        modifier = Modifier.clickable { onClick() },
    ) {
        Text(
            text = text,
            color = when {
                selected -> PrimaryFg
                badgeRed -> Color.White
                else -> TextMuted
            },
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
