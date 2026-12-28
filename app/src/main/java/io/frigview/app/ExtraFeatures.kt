package io.frigview.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.wifi.WifiManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Locale

/**
 * Reads active Wi-Fi SSID (zero GPS battery drain) for Wi-Fi SSID Auto-Mode.
 */
object WifiSsidHelper {
    @Suppress("DEPRECATION")
    fun currentSsid(context: Context): String? = runCatching {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        val info = wm.connectionInfo ?: return null
        val raw = info.ssid ?: return null
        val cleaned = raw.trim().removePrefix("\"").removeSuffix("\"")
        if (cleaned.isBlank() || cleaned == "<unknown ssid>") null else cleaned
    }.getOrNull()
}

private const val UNLOCK_WITH = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

/** Without a screen lock on the phone, turning the app lock on would shut the user out. */
fun canUnlockWithDevice(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(UNLOCK_WITH) == BiometricManager.BIOMETRIC_SUCCESS

/**
 * Biometric / Device Credential App Lock prompt.
 */
fun launchBiometricPrompt(
    activity: FragmentActivity,
    onSuccess: () -> Unit,
    onError: (String) -> Unit,
) {
    val executor = ContextCompat.getMainExecutor(activity)
    val prompt = BiometricPrompt(
        activity,
        executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onError(errString.toString())
            }
        }
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle("Unlock FrigView")
        .setSubtitle("Confirm it's you to see the cameras")
        .setAllowedAuthenticators(UNLOCK_WITH)
        .build()
    runCatching { prompt.authenticate(info) }.onFailure { onError(it.message ?: "Biometric unavailable") }
}

@Composable
fun BiometricLockOverlay(onRequestUnlock: () -> Unit) {
    EmptyState(Icons.Outlined.Lock, "FrigView is locked", "Use your fingerprint, face or PIN.") {
        ShButton("Unlock", onRequestUnlock, variant = ShVariant.Primary)
    }
}

/**
 * Generates a crisp QR code bitmap using ZXing core.
 */
fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? = runCatching {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    bmp
}.getOrNull()

/** Names a person or vehicle and decides whether to alert next time. */
@Composable
fun MarkKnownEntityDialog(
    isPerson: Boolean,
    defaultLabel: String,
    defaultPlate: String?,
    thumbModel: Any?,
    canIgnoreSpot: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (label: String, plate: String?, notifyNextTime: Boolean, ignoreSpot: Boolean) -> Unit,
) {
    var label by remember { mutableStateOf(defaultLabel) }
    var plate by remember { mutableStateOf(defaultPlate.orEmpty()) }
    var notifyNextTime by remember { mutableStateOf(false) }
    var ignoreSpot by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text(if (isPerson) "Who is this?" else "Whose vehicle is this?", color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (thumbModel != null) {
                    AsyncImage(
                        model = thumbModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(10.dp)).background(CardDark),
                    )
                }
                ShField("Name", label, { label = it }, placeholder = if (isPerson) "Postie" else "Dave's ute")
                if (!isPerson) ShField("Number plate", plate, { plate = it }, placeholder = "ABC123")
                SettingSwitch("Still alert me", "Alerts will use this name.", notifyNextTime) { notifyNextTime = it }
                if (!isPerson && canIgnoreSpot) {
                    SettingSwitch("Always parked here", "Ignores any vehicle in this exact spot unless its plate is different.", ignoreSpot) { ignoreSpot = it }
                }
                Text(
                    if (isPerson) "FrigView knows them again only when Frigate puts this name to their face, so face recognition needs to be on in Frigate."
                    else "FrigView knows a vehicle again by its plate or by the name Frigate gives it, not by how it looks.",
                    color = TextMuted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        },
        confirmButton = {
            ShButton(
                "Save",
                onClick = { onConfirm(label.trim(), plate.trim().takeIf { it.isNotBlank() }, notifyNextTime, ignoreSpot) },
                variant = ShVariant.Primary,
                enabled = label.isNotBlank(),
            )
        },
        dismissButton = { ShButton("Cancel", onDismiss) },
    )
}

/** Moves settings to another phone, by QR code or text. */
@Composable
fun ConfigExportImportDialog(
    onImportJson: (String) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var withLogins by remember { mutableStateOf(false) }
    val qrBitmap = remember(withLogins) {
        val compact = SettingsRepository.exportConfigJson(compact = true, includeSecrets = withLogins)
        if (compact.length <= 2400) generateQrBitmap(compact, 480) else null
    }
    var importText by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }.getOrNull()
        if (text == null) onToast("That file couldn't be read") else { onImportJson(text); onDismiss() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text("Move settings", color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ShTabs(listOf("Share", "Import"), page) { page = it }
                if (page == 0) {
                    SettingSwitch(
                        "Include logins",
                        if (withLogins) "Contains your passwords and Home Assistant token. Anyone who gets it can use them."
                        else "Passwords and tokens are left out.",
                        withLogins,
                    ) { withLogins = it }
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Settings as a QR code",
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(210.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                                .padding(8.dp),
                        )
                    } else {
                        Text("Too much for one QR code. Copy or share the text instead.", color = TextMuted, fontSize = 13.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShButton("Copy", {
                            clipboard.setText(AnnotatedString(SettingsRepository.exportConfigJson(includeSecrets = withLogins)))
                            onToast("Copied")
                        }, Modifier.weight(1f), icon = Icons.Outlined.ContentCopy)
                        ShButton("Share", {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, SettingsRepository.exportConfigJson(includeSecrets = withLogins))
                            }
                            context.startActivity(Intent.createChooser(send, "Share settings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }, Modifier.weight(1f), icon = Icons.Outlined.Share)
                    }
                } else {
                    ShButton("Choose a file", { pickFile.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth())
                    ShField("Settings text", importText, { importText = it }, singleLine = false, minLines = 4, maxLines = 6)
                    Text("This replaces your servers and alert settings. A file with only camera passwords leaves the rest alone.", color = TextMuted, fontSize = 13.sp)
                    ShButton("Import", { onImportJson(importText); onDismiss() }, Modifier.fillMaxWidth(), ShVariant.Primary, enabled = importText.isNotBlank())
                }
            }
        },
        confirmButton = { ShButton("Close", onDismiss) },
    )
}

/** Cameras online, recording space and detector speed, as shadcn stat cards. */
@Composable
fun FrigateHealthCards(stats: FrigateStats?, onRefresh: () -> Unit) {
    if (stats == null) {
        ShCard { ShCardTitle("System", "No figures from Frigate yet.") { ShButton("Refresh", onRefresh) } }
        return
    }
    val total = stats.cameraFps.size
    val offline = stats.offlineCameras
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                label = "Cameras",
                value = "${total - offline.size} of $total",
                note = if (offline.isEmpty()) "All online" else offline.joinToString(", ") { friendlyCameraName(it) } + " offline",
                dot = if (offline.isEmpty()) LiveGreen else AlarmRed,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            val free = stats.storageFreeGb
            val size = stats.storageTotalGb
            if (free != null && size != null && size > 0) {
                val used = (((stats.storageUsedGb ?: (size - free)) / size) * 100).toInt().coerceIn(0, 100)
                StatCard(
                    label = "Recordings",
                    value = "$used% full",
                    note = "${gigabytes(free)} free of ${gigabytes(size)}",
                    dot = if (used > 95) WarnAmber else LiveGreen,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
        if (stats.detectorInferenceMs.isNotEmpty()) {
            ShCard(padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                stats.detectorInferenceMs.forEach { (name, ms) -> SettingLine("Detector ${friendlyLabel(name)}", String.format(Locale.US, "%.1f ms", ms)) }
            }
        }
    }
}

private fun gigabytes(gb: Double): String =
    if (gb >= 1000) String.format(Locale.US, "%.1f TB", gb / 1000) else String.format(Locale.US, "%.0f GB", gb)

@Composable
private fun StatCard(label: String, value: String, note: String, dot: Color, modifier: Modifier) {
    ShCard(modifier, spacing = 4) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = TextMuted, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        }
        Text(value, color = TextBright, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text(note, color = TextMuted, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
