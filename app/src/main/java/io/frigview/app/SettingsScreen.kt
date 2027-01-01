package io.frigview.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(
    settings: AppSettings,
    cameras: Map<String, List<CameraInfo>>,
    cameraFeatures: Map<String, Map<String, Boolean>>,
    siteStats: Map<String, FrigateStats>,
    onRefreshStats: (String) -> Unit,
    onAddSite: (String) -> Unit,
    onRemoveSite: (String) -> Unit,
    onSaveSite: (SiteConfig) -> Unit,
    onToggleAutoTop: () -> Unit,
    onToggleBiometric: (Boolean) -> Unit,
    onMoveCameraOrder: (String, String, Int) -> Unit,
    onToggleHideCamera: (String, String) -> Unit,
    onSetFeature: (String, String, String, Boolean) -> Unit,
    onBackup: (String) -> Unit,
    onImportConfig: (String) -> Unit,
    onUpdateNotif: ((NotificationPrefs) -> NotificationPrefs) -> Unit,
    onSilenceCamera: (String, String, Int) -> Unit,
    onAddPlate: (String, String, String?) -> Unit,
    onRemovePlate: (AllowedPlate) -> Unit,
    onCaptureParked: (String, String, String) -> Unit,
    onImportPhoto: (Uri, String, String) -> Unit,
    onRemoveCar: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    var showConfigDialog by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val site = settings.activeSite()
    val cams = cameras[site.id].orEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgDark),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (site.hasAnyUrl()) item { FrigateHealthCards(siteStats[site.id]) { onRefreshStats(site.id) } }

        items(settings.sites, key = { it.id }) { s ->
            SiteEditorCard(
                site = s,
                cams = cameras[s.id].orEmpty(),
                canRemove = settings.sites.size > 1,
                onSave = onSaveSite,
                onRemove = { onRemoveSite(s.id) },
            )
        }
        item { ShButton("Add another Frigate server", { onAddSite("") }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Add) }

        item { AlertsCard(settings.notifPrefs, site, cams, onUpdateNotif, onSilenceCamera) }
        item { KnownCard(settings, site, cams, onAddPlate, onRemovePlate, onCaptureParked, onImportPhoto, onRemoveCar) }

        if (cams.isNotEmpty()) {
            item {
                ShCard {
                    ShCardTitle("Cameras at ${site.name}", "Order, visibility on the live screen, and what Frigate does with each one.")
                    SettingSwitch("Busy cameras first", "Moves a camera to the top when something is moving.", settings.autoBringActiveToTop) { onToggleAutoTop() }
                    val order = settings.customCameraOrder[site.id].orEmpty().withIndex().associate { it.value to it.index }
                    cams.sortedBy { order[it.id] ?: 999 }.forEach { cam ->
                        val isHidden = "${site.id}:${cam.id}" in settings.hiddenCameras
                        ShDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (isHidden) "${cam.label} (hidden)" else cam.label,
                                    color = if (isHidden) TextMuted else TextBright,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                ShIconButton(
                                    if (isHidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    if (isHidden) "Show ${cam.label} on main view" else "Hide ${cam.label} from main view",
                                    { onToggleHideCamera(site.id, cam.id) },
                                    tint = if (isHidden) TextMuted else TextBright,
                                    outlined = false,
                                )
                                ShIconButton(Icons.Outlined.KeyboardArrowUp, "Move ${cam.label} up", { onMoveCameraOrder(site.id, cam.id, -1) }, tint = TextMuted, outlined = false)
                                ShIconButton(Icons.Outlined.KeyboardArrowDown, "Move ${cam.label} down", { onMoveCameraOrder(site.id, cam.id, 1) }, tint = TextMuted, outlined = false)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FeaturePills(cameraFeatures["${site.id}:${cam.id}"].orEmpty()) { feature, on -> onSetFeature(site.id, cam.id, feature, on) }
                            }
                        }
                    }
                }
            }
        }

        item {
            ShCard {
                ShCardTitle("This phone")
                SettingSwitch("App lock", "Asks for your fingerprint, face or PIN when you open or come back to FrigView.", settings.biometricLockEnabled, onCheckedChange = onToggleBiometric)
                ShButton("Back up or move settings", { showConfigDialog = true }, Modifier.fillMaxWidth(), icon = Icons.Outlined.QrCode2)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShButton("Privacy policy", { reading = "Privacy policy" to R.raw.privacy }, Modifier.weight(1f))
                ShButton("Open-source licences", { reading = "Open-source licences" to R.raw.licences }, Modifier.weight(1.3f))
            }
            Text("FrigView ${BuildConfig.VERSION_NAME}", color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(4.dp))
            Text(
                "FrigView is an independent app. It isn't made, sponsored or endorsed by Frigate, Inc., the Open Home Foundation (Home Assistant) or Nabu Casa.",
                color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(4.dp),
            )
        }
    }

    if (showConfigDialog) ConfigExportImportDialog(onBackup, onImportConfig, onToast) { showConfigDialog = false }
    reading?.let { (title, text) -> DocumentDialog(title, text) { reading = null } }
}

@Composable
private fun AlertsCard(
    prefs: NotificationPrefs,
    site: SiteConfig,
    cams: List<CameraInfo>,
    onUpdate: ((NotificationPrefs) -> NotificationPrefs) -> Unit,
    onSilenceCamera: (String, String, Int) -> Unit,
) {
    var silencing by remember { mutableStateOf<CameraInfo?>(null) }
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refused = !ok
        if (ok) onUpdate { it.copy(enabled = true) }
    }
    ShCard(spacing = 14) {
        ShCardTitle("Alerts")
        SettingSwitch("Watch for alerts", "Keeps checking Frigate in the background, and starts again after a restart.", prefs.enabled) { v ->
            val mustAsk = v && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (mustAsk) {
                askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                refused = false
                onUpdate { it.copy(enabled = v) }
            }
        }
        if (refused && !prefs.enabled) {
            StatusLine(false to "Alerts are still off, because Android doesn't let FrigView show notifications.")
            ShButton("Open Android's settings", { openNotificationSettings(context) }, Modifier.fillMaxWidth())
        }
        if (!prefs.enabled) return@ShCard
        ShDivider()
        SettingSwitch("People", null, prefs.peopleEnabled) { v -> onUpdate { it.copy(peopleEnabled = v) } }
        SettingSwitch("Vehicles", "Stays quiet for the ones you marked as known.", prefs.vehiclesEnabled) { v -> onUpdate { it.copy(vehiclesEnabled = v) } }
        SettingSwitch("Outdoor cameras only", "Uses the outdoor cameras you choose under each server.", prefs.outdoorOnly) { v -> onUpdate { it.copy(outdoorOnly = v) } }
        if (prefs.outdoorOnly && cams.isNotEmpty() && cams.none { it.isOutdoor }) {
            StatusLine(false to "No outdoor cameras are chosen for ${site.name}, so it sends no alerts.")
        }
        SettingSwitch(
            "Only at night",
            "From ${prefs.nightStartHour}:00 to ${prefs.nightEndHour}:00, or whenever Night is on.",
            prefs.nightModeOnly,
        ) { v -> onUpdate { it.copy(nightModeOnly = v) } }
        ShDivider()
        SettingSwitch("Sound", null, prefs.gentleSound) { v -> onUpdate { it.copy(gentleSound = v) } }
        SettingSwitch("Vibrate", null, prefs.vibrate) { v -> onUpdate { it.copy(vibrate = v) } }
        ShButton("Send the last alert again", { AlertMonitorService.sendLastAgain(context) }, Modifier.fillMaxWidth())
        if (cams.isNotEmpty()) {
            ShDivider()
            Text("Silence for a while", color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(cams) { cam ->
                    val left = silenceLeft(prefs.snoozedCameras["${site.id}:${cam.id}"])
                    UniFiFilterPill(if (left == null) cam.label else "${cam.label}, $left", left != null) { silencing = cam }
                }
            }
            Text("Never alert from", color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(cams) { cam ->
                    val key = "${site.id}:${cam.id}"
                    val muted = key in prefs.mutedCameras
                    UniFiFilterPill(cam.label, muted) {
                        onUpdate { it.copy(mutedCameras = if (muted) it.mutedCameras - key else it.mutedCameras + key) }
                    }
                }
            }
        }
    }
}

/** "42 min" or "7 h", or null when it isn't silenced. */
private fun silenceLeft(untilSec: Long?): String? {
    val minutes = ((untilSec ?: 0L) - System.currentTimeMillis() / 1000L + 59) / 60
    return if (minutes <= 0) null else if (minutes < 100) "$minutes min" else "${(minutes + 30) / 60} h"
}

@Composable
fun SilenceCameraDialog(camera: String, untilSec: Long?, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val left = silenceLeft(untilSec)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text("Silence $camera", color = TextBright, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (left == null) "No alerts from this camera for:" else "Silenced for another $left.",
                    color = TextMuted, fontSize = 14.sp,
                )
                SILENCE_CHOICES.forEach { (minutes, label) -> ShButton(label, { onPick(minutes); onDismiss() }, Modifier.fillMaxWidth()) }
                if (left != null) ShButton("Alert me again", { onPick(0); onDismiss() }, Modifier.fillMaxWidth(), ShVariant.Primary)
            }
        },
        confirmButton = { ShButton("Cancel", onDismiss) },
    )
}

@Composable
private fun KnownCard(
    settings: AppSettings,
    site: SiteConfig,
    cams: List<CameraInfo>,
    onAddPlate: (String, String, String?) -> Unit,
    onRemovePlate: (AllowedPlate) -> Unit,
    onCaptureParked: (String, String, String) -> Unit,
    onImportPhoto: (Uri, String, String) -> Unit,
    onRemoveCar: (String) -> Unit,
) {
    var plate by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var everywhere by remember { mutableStateOf(false) }
    val several = settings.sites.size > 1
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            onImportPhoto(uri, name.trim(), plate)
            plate = ""
            name = ""
        }
    }
    val siteCars = remember(settings.allowedCars, site.id) {
        settings.allowedCars.filter { it.siteId == site.id || it.siteId.isBlank() }
    }
    ShCard(spacing = 14) {
        ShCardTitle("Known at ${site.name}", "They stay quiet unless you asked to be told.")
        settings.allowedPlates.filter { it.siteId == null || it.siteId == site.id }.forEach { p ->
            val notes = (if (several && p.siteId == null) ", at every server" else "") + (if (p.notifyOnMatch) ", still alerts" else "")
            RemovableRow(p.label.ifBlank { p.plate }, p.plate + notes, "Remove ${p.plate}") { onRemovePlate(p) }
        }
        siteCars.forEach { car ->
            val kind = when {
                car.isParked -> "Parked spot, ${friendlyCameraName(car.camera.orEmpty())}"
                car.entityType == "person" -> "Person, matched by name"
                !car.plate.isNullOrBlank() -> car.plate
                else -> "Vehicle, matched by name"
            }
            RemovableRow(
                car.label,
                kind + if (car.notifyOnMatch) ", still alerts" else "",
                "Remove ${car.label}",
                image = File(car.imagePath).takeIf { car.imagePath.isNotBlank() && it.exists() },
            ) { onRemoveCar(car.id) }
        }
        ShDivider()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShField("Number plate", plate, { plate = it }, Modifier.weight(1f), placeholder = "ABC123")
            ShField("Name", name, { name = it }, Modifier.weight(1.2f), placeholder = "Dave's ute")
        }
        if (several) SettingSwitch("At every server", "Off means only at ${site.name}. A photo always belongs to ${site.name}.", everywhere) { everywhere = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val ready = normalizePlate(plate).isNotEmpty()
            ShButton("Add vehicle", { onAddPlate(plate, name, if (everywhere && several) null else site.id); plate = ""; name = "" }, Modifier.weight(1f), ShVariant.Primary, enabled = ready)
            ShButton("With photo", {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }, Modifier.weight(1f), icon = Icons.Outlined.PhotoLibrary, enabled = ready)
        }
        if (cams.isNotEmpty()) {
            Text("Ignore the car parked now at", color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(cams.filter { it.isOutdoor }.ifEmpty { cams }) { cam ->
                    UniFiFilterPill(cam.label, false) { onCaptureParked(site.id, cam.id, name.trim()); name = "" }
                }
            }
        }
    }
}

@Composable
private fun RemovableRow(title: String, subtitle: String?, removeLabel: String, image: File? = null, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (image != null) {
            AsyncImage(
                model = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(56.dp, 40.dp).clip(RoundedCornerShape(6.dp)).background(CardDark),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = TextMuted, fontSize = 13.sp)
        }
        ShIconButton(Icons.Outlined.Close, removeLabel, onRemove, tint = TextMuted, outlined = false)
    }
}

@Composable
private fun HeaderEditor(headers: List<CustomHeader>, onChange: (List<CustomHeader>) -> Unit) {
    headers.forEachIndexed { idx, h ->
        fun set(next: CustomHeader) = onChange(headers.mapIndexed { i, old -> if (i == idx) next else old })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            ShField(null, h.key, { set(h.copy(key = it)) }, Modifier.weight(1f), placeholder = "Header")
            ShField(null, h.value, { set(h.copy(value = it)) }, Modifier.weight(1.2f), placeholder = "Value", secret = true)
            ShIconButton(Icons.Outlined.Close, "Remove header", { onChange(headers.filterIndexed { i, _ -> i != idx }) }, tint = TextMuted, outlined = false)
        }
    }
}

@Composable
private fun Fold(title: String, summary: String, open: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onToggle() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(summary, color = TextMuted, fontSize = 13.sp)
        }
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = if (open) "Close" else "Open", tint = TextMuted)
    }
}

@Composable
private fun SiteEditorCard(site: SiteConfig, cams: List<CameraInfo>, canRemove: Boolean, onSave: (SiteConfig) -> Unit, onRemove: () -> Unit) {
    val scope = rememberCoroutineScope()
    var draft by remember(site) { mutableStateOf(site) }
    var outdoorCsv by remember(site) { mutableStateOf(site.outdoorCameras.joinToString(", ")) }
    var open by remember(site.id) { mutableStateOf(!site.hasAnyUrl()) }
    var showAway by remember(site.id) { mutableStateOf(false) }
    var showHa by remember(site.id) { mutableStateOf(false) }
    var status by remember(site.id) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var haStatus by remember(site.id) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember(site.id) { mutableStateOf(false) }
    var untrusted by remember(site.id) { mutableStateOf<Pair<ServerCert, () -> Unit>?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var passwordNames by remember(site.id) { mutableStateOf(site.cameraPasswords.keys.toList()) }
    LaunchedEffect(site, open) {
        if (open && site.hasAnyUrl()) FrigateApi.rawConfig(site)?.let { passwordNames = cameraPasswordNames(it) }
    }

    val certPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            SettingsRepository.importClientCert(uri, draft.id)
                .onSuccess { draft = draft.copy(clientCertPath = it) }
                .onFailure { status = false to "That certificate couldn't be opened: ${it.message}" }
        }
    }
    var certCheck by remember { mutableStateOf<Result<String>?>(null) }
    LaunchedEffect(draft.clientCertPath, draft.clientCertPassword) {
        certCheck = null
        if (draft.clientCertPath.isBlank()) return@LaunchedEffect
        delay(400)
        certCheck = withContext(Dispatchers.IO) { NetworkClients.inspectClientCert(draft.clientCertPath, draft.clientCertPassword) }
    }
    fun outdoorNames() = outdoorCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    fun cleaned() = draft.copy(
        outdoorCameras = outdoorNames(),
        customHeaders = draft.customHeaders.filter { it.key.isNotBlank() },
        haCustomHeaders = draft.haCustomHeaders.filter { it.key.isNotBlank() },
    )
    fun addHeaders(vararg names: String) {
        val have = draft.customHeaders.map { it.key.lowercase() }
        draft = draft.copy(customHeaders = draft.customHeaders + names.filter { it.isEmpty() || it.lowercase() !in have }.map { CustomHeader(it, "") })
    }

    /** Shows the certificate a test stumbled over. Accepting it runs the test again. */
    suspend fun lookAtCertificate(problem: Throwable?, onProblem: (String) -> Unit, again: () -> Unit) {
        val url = (problem as? CertificateNotTrusted)?.url ?: return
        NetworkClients.serverCertificate(url)
            .onSuccess { untrusted = it to again }
            .onFailure { onProblem("The server's certificate couldn't be read: ${it.message}") }
    }
    fun test() {
        scope.launch {
            testing = true
            val res = FrigateApi.testConnection(cleaned())
            status = res.isSuccess to res.getOrElse { it.message ?: "No answer" }
            lookAtCertificate(res.exceptionOrNull(), { status = false to it }, ::test)
            testing = false
        }
    }
    fun testHa() {
        scope.launch {
            haStatus = true to "Testing"
            val res = HomeAssistantApi.testHaConnection(cleaned())
            haStatus = res.isSuccess to res.getOrElse { it.message ?: "No answer" }
            lookAtCertificate(res.exceptionOrNull(), { haStatus = false to it }, ::testHa)
        }
    }

    ShCard(spacing = 14) {
        Fold(site.name.ifBlank { "Frigate server" }, site.baseUrl.ifBlank { site.externalUrl }.ifBlank { "Not connected yet" }.let(::withoutLogin).substringAfter("://"), open) { open = !open }
        if (!open) return@ShCard

        ShField("Name", draft.name, { draft = draft.copy(name = it) })
        ShField("Address at home", draft.baseUrl, { draft = draft.copy(baseUrl = it) }, placeholder = "frigate.home or http://192.168.1.50:5000")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShField("User", draft.username, { draft = draft.copy(username = it) }, Modifier.weight(1f), placeholder = "Optional")
            ShField("Password", draft.password, { draft = draft.copy(password = it) }, Modifier.weight(1f), placeholder = "Optional", secret = true)
        }
        if (cams.isEmpty()) {
            ShField("Outdoor cameras", outdoorCsv, { outdoorCsv = it }, placeholder = "Gate, Driveway")
        } else {
            Text("Outdoor cameras", color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            val chosen = outdoorNames()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(cams, key = { it.id }) { cam ->
                    val on = cam.id in chosen
                    UniFiFilterPill(cam.label, on) { outdoorCsv = (if (on) chosen - cam.id else chosen + cam.id).joinToString(", ") }
                }
            }
            if (chosen.isEmpty() && cams.any { it.isOutdoor }) {
                Text("None chosen, so the outdoor group in Frigate is used.", color = TextMuted, fontSize = 13.sp)
            }
        }
        ShField("Address for talking (RTSP)", draft.rtspBaseUrl, { draft = draft.copy(rtspBaseUrl = it) }, placeholder = "frigate.home or rtsp://192.168.1.50:8554")
        passwordNames.forEach { name ->
            ShField("Camera password $name", draft.cameraPasswords[name].orEmpty(), { draft = draft.copy(cameraPasswords = draft.cameraPasswords + (name to it)) }, placeholder = "Needed to talk", secret = true)
        }
        SettingSwitch("Alerts from this server", null, draft.notificationsEnabled) { draft = draft.copy(notificationsEnabled = it) }

        ShDivider()
        val away = buildList {
            if (draft.externalUrl.isNotBlank()) add("outside address")
            if (draft.customHeaders.isNotEmpty()) add("headers")
            if (draft.proxyBasicUser.isNotBlank()) add("proxy login")
            if (draft.clientCertPath.isNotBlank()) add("certificate")
        }
        Fold("Away from home", if (away.isEmpty()) "Not set up" else away.joinToString(", ").replaceFirstChar { it.uppercase() }, showAway) { showAway = !showAway }
        if (showAway) {
            ShField("Outside address", draft.externalUrl, { draft = draft.copy(externalUrl = it) }, placeholder = "frigate.example.com")
            Text("Extra headers your proxy needs", color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { UniFiFilterPill("Pangolin", false) { addHeaders("P-Access-Token-Id", "P-Access-Token") } }
                item { UniFiFilterPill("Cloudflare", false) { addHeaders("CF-Access-Client-Id", "CF-Access-Client-Secret") } }
                item { UniFiFilterPill("API key", false) { addHeaders("X-Api-Key") } }
                item { UniFiFilterPill("Other", false) { addHeaders("") } }
            }
            HeaderEditor(draft.customHeaders) { draft = draft.copy(customHeaders = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShField("Proxy user", draft.proxyBasicUser, { draft = draft.copy(proxyBasicUser = it) }, Modifier.weight(1f))
                ShField("Proxy password", draft.proxyBasicPass, { draft = draft.copy(proxyBasicPass = it) }, Modifier.weight(1f), secret = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShButton(
                    if (draft.clientCertPath.isBlank()) "Add client certificate" else "Replace certificate",
                    { certPicker.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*")) },
                    Modifier.weight(1f),
                )
                if (draft.clientCertPath.isNotBlank()) {
                    ShButton("Remove", { draft = draft.copy(clientCertPath = "", clientCertPassword = "") }, variant = ShVariant.Ghost)
                }
            }
            if (draft.clientCertPath.isNotBlank()) {
                ShField("Certificate password", draft.clientCertPassword, { draft = draft.copy(clientCertPassword = it) }, secret = true)
                certCheck?.let { StatusLine(it.isSuccess to it.getOrElse { e -> e.message ?: "Wrong password or damaged file" }) }
            }
        }

        ShDivider()
        SettingSwitch(
            "Allow unencrypted logins",
            "Sends your passwords and tokens over plain http when a server in your own network has no https. Others on that network could read them. Never used for addresses outside it.",
            draft.allowHttp,
        ) { draft = draft.copy(allowHttp = it) }
        if (!draft.allowHttp && draft.addresses().any { it.trim().startsWith("http://", ignoreCase = true) }) {
            Text("An address that starts with http:// always sends its login unencrypted, inside your own network only.", color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        draft.trustedCerts.forEach { (endpoint, fingerprint) ->
            RemovableRow("Accepted certificate", "$endpoint, ${fingerprint.take(11)}…", "Stop accepting the certificate of $endpoint") {
                draft = draft.copy(trustedCerts = draft.trustedCerts - endpoint)
            }
        }

        ShDivider()
        Fold("Home Assistant", if (draft.hasHaConfigured()) "Connected to this server" else "Doors, lights and sirens. Optional.", showHa) { showHa = !showHa }
        if (showHa) {
            ShField("Address at home", draft.haUrl, { draft = draft.copy(haUrl = it) }, placeholder = "homeassistant.local or http://192.168.1.50:8123")
            ShField("Outside or cloud address", draft.haExternalUrl, { draft = draft.copy(haExternalUrl = it) }, placeholder = "example.ui.nabu.casa")
            ShField("Long-lived access token", draft.haToken, { draft = draft.copy(haToken = it) }, secret = true)
            HeaderEditor(draft.haCustomHeaders) { draft = draft.copy(haCustomHeaders = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShButton("Test Home Assistant", ::testHa, Modifier.weight(1f))
                ShButton("Add header", { draft = draft.copy(haCustomHeaders = draft.haCustomHeaders + CustomHeader("", "")) }, variant = ShVariant.Ghost)
            }
            haStatus?.let { StatusLine(it) }
            ShField("Front door lock", draft.lockEntity, { draft = draft.copy(lockEntity = it) }, placeholder = "lock.front_door")
            ShField("Entrance door lock", draft.secondLockEntity, { draft = draft.copy(secondLockEntity = it) }, placeholder = "lock.entrance_door")
            ShField("Floodlights", draft.floodlightsEntity, { draft = draft.copy(floodlightsEntity = it) }, placeholder = "light.outside")
            ShField("Indoor lights", draft.indoorLightsEntity, { draft = draft.copy(indoorLightsEntity = it) }, placeholder = "light.inside")
            ShField("Siren", draft.alarmsEntity, { draft = draft.copy(alarmsEntity = it) }, placeholder = "input_boolean.all_sirens")
            ShField("Alarm panel", draft.alarmPanelEntity, { draft = draft.copy(alarmPanelEntity = it) }, placeholder = "alarm_control_panel.alarmo")
            ShField("Script that speaks", draft.ttsScriptEntity, { draft = draft.copy(ttsScriptEntity = it) }, placeholder = "script.camera_tts")
        }

        ShDivider()
        status?.let { StatusLine(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShButton(if (testing) "Testing" else "Test", ::test, Modifier.weight(1f), enabled = !testing)
            ShButton("Save", { onSave(cleaned()) }, Modifier.weight(1f), ShVariant.Primary)
        }
        if (canRemove) ShButton("Remove this server", { confirmRemove = true }, Modifier.fillMaxWidth(), ShVariant.Ghost)
    }

    if (confirmRemove) {
        ConfirmDialog(
            "Remove ${site.name}?",
            "Its address and logins are deleted from this phone. Frigate itself isn't touched.",
            "Remove",
            destructive = true,
            onDismiss = { confirmRemove = false },
            onConfirm = onRemove,
        )
    }
    untrusted?.let { (cert, again) ->
        CertificateDialog(cert, draft.trustedCerts[cert.endpoint], onDismiss = { untrusted = null }) {
            untrusted = null
            draft = draft.copy(trustedCerts = draft.trustedCerts + (cert.endpoint to cert.fingerprint))
            again()
        }
    }
}

/** [before] is the certificate accepted earlier for the same address, if any. */
@Composable
private fun CertificateDialog(cert: ServerCert, before: String?, onDismiss: () -> Unit, onTrust: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text("Is this your server?", color = TextBright, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (before != null && before != cert.fingerprint) {
                    StatusLine(false to "This is not the certificate you accepted before. That is normal if you just renewed it. If you didn't, someone may be pretending to be your server.")
                }
                Text(
                    "${cert.endpoint} showed a certificate this phone doesn't know. Accept it only if the fingerprint is the same as on your server.",
                    color = TextMuted, fontSize = 14.sp, lineHeight = 20.sp,
                )
                Text(cert.fingerprint, color = TextBright, fontSize = 13.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace)
                Text("${cert.subject}\nValid until ${cert.expires}", color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp)
                Text("Press Save afterwards to keep it.", color = TextMuted, fontSize = 13.sp)
            }
        },
        confirmButton = { ShButton("Accept", onTrust, variant = ShVariant.Primary) },
        dismissButton = { ShButton("Cancel", onDismiss) },
    )
}

@Composable
private fun StatusLine(status: Pair<Boolean, String>) {
    Text(status.second, color = if (status.first) TextBright else AlarmRed, fontSize = 13.sp, lineHeight = 18.sp)
}
