package io.frigview.app

import android.Manifest
import android.content.Context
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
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
    onImportConfig: (String) -> Unit,
    onUpdateNotif: ((NotificationPrefs) -> NotificationPrefs) -> Unit,
    onSilenceCamera: (String, String, Int) -> Unit,
    onAddPlate: (String, String) -> Unit,
    onRemovePlate: (String) -> Unit,
    onCaptureParked: (String, String, String) -> Unit,
    onImportPhoto: (Uri, String, String) -> Unit,
    onRemoveCar: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    var showConfigDialog by remember { mutableStateOf(false) }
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
                canRemove = settings.sites.size > 1,
                onSave = onSaveSite,
                onRemove = { onRemoveSite(s.id) },
            )
        }
        item { ShButton("Add another Frigate server", { onAddSite("") }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Add) }

        item { AlertsCard(settings.notifPrefs, site, cams, onUpdateNotif, onSilenceCamera) }
        item { TrustedWifiCard(settings.notifPrefs, onUpdateNotif, onToast) }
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
                ShButton("Move settings to another phone", { showConfigDialog = true }, Modifier.fillMaxWidth(), icon = Icons.Outlined.QrCode2)
            }
        }
        item {
            Text("FrigView ${BuildConfig.VERSION_NAME}", color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(4.dp))
        }
    }

    if (showConfigDialog) ConfigExportImportDialog(onImportConfig, onToast) { showConfigDialog = false }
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
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    ShCard(spacing = 14) {
        ShCardTitle("Alerts")
        SettingSwitch("Watch for alerts", "Keeps checking Frigate in the background, and starts again after a restart.", prefs.enabled) { v ->
            if (v && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            onUpdate { it.copy(enabled = v) }
        }
        if (!prefs.enabled) return@ShCard
        ShDivider()
        SettingSwitch("People", null, prefs.peopleEnabled) { v -> onUpdate { it.copy(peopleEnabled = v) } }
        SettingSwitch("Vehicles", "Stays quiet for the ones you marked as known.", prefs.vehiclesEnabled) { v -> onUpdate { it.copy(vehiclesEnabled = v) } }
        SettingSwitch("Outdoor cameras only", "Uses the outdoor cameras you list under each server.", prefs.outdoorOnly) { v -> onUpdate { it.copy(outdoorOnly = v) } }
        SettingSwitch(
            "Only at night",
            "From ${prefs.nightStartHour}:00 to ${prefs.nightEndHour}:00, or whenever Night is on.",
            prefs.nightModeOnly,
        ) { v -> onUpdate { it.copy(nightModeOnly = v) } }
        ShDivider()
        SettingSwitch("Sound", null, prefs.gentleSound) { v -> onUpdate { it.copy(gentleSound = v) } }
        SettingSwitch("Vibrate", null, prefs.vibrate) { v -> onUpdate { it.copy(vibrate = v) } }
        val context = LocalContext.current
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

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Composable
private fun TrustedWifiCard(
    prefs: NotificationPrefs,
    onUpdate: ((NotificationPrefs) -> NotificationPrefs) -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    var checks by remember { mutableIntStateOf(0) }
    val canRead = remember(checks) { granted(context, Manifest.permission.ACCESS_FINE_LOCATION) }
    val always = remember(checks) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }
    val current = remember(checks) { WifiSsidHelper.currentSsid(context) }
    var ssid by remember { mutableStateOf("") }

    // Android wants these asked one after the other, never together.
    val askAlways = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        checks++
        if (!ok) onToast("Choose Allow all the time, or alerts can't be muted while the app is closed")
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        checks++
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) askAlways.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else onToast("Without precise location Android hides the Wi-Fi name")
    }
    fun ask() {
        if (!canRead) askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        else if (!always && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) askAlways.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }
    fun add(name: String) = onUpdate { it.copy(trustedWifiSsids = (it.trustedWifiSsids + name).distinct()) }

    ShCard(spacing = 14) {
        SettingSwitch("Mute on trusted Wi-Fi", "No alerts while this phone is on a network you list here.", prefs.autoMuteOnTrustedWifi) { v ->
            onUpdate { it.copy(autoMuteOnTrustedWifi = v) }
            if (v) ask()
        }
        if (!prefs.autoMuteOnTrustedWifi) return@ShCard
        if (!canRead || !always) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = WarnAmber, modifier = Modifier.size(20.dp))
                Text(
                    "Not working yet. Android only shows the Wi-Fi name to apps allowed to use location all the time. FrigView doesn't store or send it.",
                    color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f),
                )
            }
            ShButton("Allow location", { ask() }, Modifier.fillMaxWidth(), ShVariant.Primary)
        }
        prefs.trustedWifiSsids.forEach { name ->
            RemovableRow(name, null, "Remove $name") { onUpdate { it.copy(trustedWifiSsids = it.trustedWifiSsids - name) } }
        }
        if (current != null && current !in prefs.trustedWifiSsids) {
            ShButton("Trust $current", { add(current) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Wifi)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ShField(null, ssid, { ssid = it }, Modifier.weight(1f), placeholder = "Another network name")
            ShButton("Add", { add(ssid.trim()); ssid = "" }, enabled = ssid.isNotBlank())
        }
    }
}

@Composable
private fun KnownCard(
    settings: AppSettings,
    site: SiteConfig,
    cams: List<CameraInfo>,
    onAddPlate: (String, String) -> Unit,
    onRemovePlate: (String) -> Unit,
    onCaptureParked: (String, String, String) -> Unit,
    onImportPhoto: (Uri, String, String) -> Unit,
    onRemoveCar: (String) -> Unit,
) {
    var plate by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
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
        settings.allowedPlates.forEach { p ->
            RemovableRow(p.label.ifBlank { p.plate }, p.plate + if (p.notifyOnMatch) ", still alerts" else "", "Remove ${p.plate}") { onRemovePlate(p.plate) }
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val ready = normalizePlate(plate).isNotEmpty()
            ShButton("Add vehicle", { onAddPlate(plate, name); plate = ""; name = "" }, Modifier.weight(1f), ShVariant.Primary, enabled = ready)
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
private fun SiteEditorCard(site: SiteConfig, canRemove: Boolean, onSave: (SiteConfig) -> Unit, onRemove: () -> Unit) {
    val scope = rememberCoroutineScope()
    var draft by remember(site) { mutableStateOf(site) }
    var outdoorCsv by remember(site) { mutableStateOf(site.outdoorCameras.joinToString(", ")) }
    var open by remember(site.id) { mutableStateOf(!site.hasAnyUrl()) }
    var showAway by remember(site.id) { mutableStateOf(false) }
    var showHa by remember(site.id) { mutableStateOf(false) }
    var status by remember(site.id) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var haStatus by remember(site.id) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember(site.id) { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var passwordNames by remember(site.id) { mutableStateOf(site.cameraPasswords.keys.toList()) }
    LaunchedEffect(site, open) {
        if (open && site.hasAnyUrl()) FrigateApi.rawConfig(site)?.let { passwordNames = cameraPasswordNames(it) }
    }

    val certPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            SettingsRepository.importClientCert(uri, draft.id)
                .onSuccess { draft = draft.copy(clientCertPath = it) }
                .onFailure { status = false to "That certificate couldn't be opened: ${it.message}" }
        }
    }
    val certCheck = remember(draft.clientCertPath, draft.clientCertPassword) {
        if (draft.clientCertPath.isBlank()) null else NetworkClients.inspectClientCert(draft.clientCertPath, draft.clientCertPassword)
    }
    fun cleaned() = draft.copy(
        outdoorCameras = outdoorCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        customHeaders = draft.customHeaders.filter { it.key.isNotBlank() },
        haCustomHeaders = draft.haCustomHeaders.filter { it.key.isNotBlank() },
    )
    fun addHeaders(vararg names: String) {
        val have = draft.customHeaders.map { it.key.lowercase() }
        draft = draft.copy(customHeaders = draft.customHeaders + names.filter { it.isEmpty() || it.lowercase() !in have }.map { CustomHeader(it, "") })
    }

    ShCard(spacing = 14) {
        Fold(site.name.ifBlank { "Frigate server" }, site.baseUrl.ifBlank { site.externalUrl }.ifBlank { "Not connected yet" }.substringAfter("://").substringAfter('@'), open) { open = !open }
        if (!open) return@ShCard

        ShField("Name", draft.name, { draft = draft.copy(name = it) })
        ShField("Address at home", draft.baseUrl, { draft = draft.copy(baseUrl = it) }, placeholder = "frigate.home or http://192.168.1.50:5000")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShField("User", draft.username, { draft = draft.copy(username = it) }, Modifier.weight(1f), placeholder = "Optional")
            ShField("Password", draft.password, { draft = draft.copy(password = it) }, Modifier.weight(1f), placeholder = "Optional", secret = true)
        }
        ShField("Outdoor cameras", outdoorCsv, { outdoorCsv = it }, placeholder = "Gate, Driveway")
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
            "Accept self-signed certificates",
            "Only for a Frigate you run yourself with its own https certificate. Leave off otherwise.",
            draft.allowSelfSignedTls,
        ) { draft = draft.copy(allowSelfSignedTls = it) }

        ShDivider()
        Fold("Home Assistant", if (draft.hasHaConfigured()) "Connected to this server" else "Doors, lights and sirens. Optional.", showHa) { showHa = !showHa }
        if (showHa) {
            ShField("Address at home", draft.haUrl, { draft = draft.copy(haUrl = it) }, placeholder = "homeassistant.local or http://192.168.1.50:8123")
            ShField("Outside or cloud address", draft.haExternalUrl, { draft = draft.copy(haExternalUrl = it) }, placeholder = "example.ui.nabu.casa")
            ShField("Long-lived access token", draft.haToken, { draft = draft.copy(haToken = it) }, secret = true)
            HeaderEditor(draft.haCustomHeaders) { draft = draft.copy(haCustomHeaders = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShButton("Test Home Assistant", {
                    scope.launch {
                        haStatus = true to "Testing"
                        val res = HomeAssistantApi.testHaConnection(cleaned())
                        haStatus = res.isSuccess to res.getOrElse { it.message ?: "No answer" }
                    }
                }, Modifier.weight(1f))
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
            ShButton(if (testing) "Testing" else "Test", {
                scope.launch {
                    testing = true
                    val res = FrigateApi.testConnection(cleaned())
                    status = res.isSuccess to res.getOrElse { it.message ?: "No answer" }
                    testing = false
                }
            }, Modifier.weight(1f), enabled = !testing)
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
}

@Composable
private fun StatusLine(status: Pair<Boolean, String>) {
    Text(status.second, color = if (status.first) TextBright else AlarmRed, fontSize = 13.sp, lineHeight = 18.sp)
}
