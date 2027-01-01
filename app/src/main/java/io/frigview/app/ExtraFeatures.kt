package io.frigview.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.PersistableBundle
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

fun openNotificationSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

/** A text that comes with the app. Lines that start with ## are headings. */
@Composable
fun DocumentDialog(title: String, text: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val parts = remember(text) {
        context.resources.openRawResource(text).use { it.readBytes().decodeToString() }.replace("\r\n", "\n").split("\n\n")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text(title, color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(parts) { part ->
                    if (part.startsWith("## ")) Text(part.removePrefix("## "), color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    else Text(part, color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        },
        confirmButton = { ShButton("Close", onDismiss) },
    )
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
fun BiometricLockOverlay(error: String?, onRequestUnlock: () -> Unit) {
    EmptyState(Icons.Outlined.Lock, "FrigView is locked", error ?: "Use your fingerprint, face or PIN.") {
        ShButton("Unlock", onRequestUnlock, variant = ShVariant.Primary)
    }
}

/** Instead of the app, which would look as if nothing had ever been set up. */
@Composable
fun SettingsLockedScreen(onTryAgain: () -> Unit, onStartAgain: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    EmptyState(Icons.Outlined.Lock, "Can't open your settings", SettingsStore.LOCKED) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            ShButton("Try again", onTryAgain, variant = ShVariant.Primary)
            ShButton("Start again without them", { confirm = true })
        }
    }
    if (confirm) ConfirmDialog(
        title = "Start again?",
        text = "Your servers, logins, known plates and people will be gone for good. Only do this if restarting the phone didn't help.",
        confirm = "Start again",
        destructive = true,
        onDismiss = { confirm = false },
        onConfirm = onStartAgain,
    )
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

/** Backs settings up, or moves them to another phone by QR code, text or file. */
@Composable
fun ConfigExportImportDialog(
    onBackup: (password: String) -> Unit,
    onImportJson: (String) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var withLogins by remember { mutableStateOf(false) }
    var withKnown by remember { mutableStateOf(false) }
    fun export() = SettingsRepository.exportConfigJson(includeSecrets = withLogins, includeKnown = withKnown)
    val qrBitmap = remember(withLogins, withKnown) {
        val compact = SettingsRepository.exportConfigJson(compact = true, includeSecrets = withLogins, includeKnown = withKnown)
        if (compact.length <= 2400) generateQrBitmap(compact, 480) else null
    }
    var importText by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val locked = remember(importText) { Backup.isOne(importText) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = SettingsRepository.readImportFile(uri)
            when {
                text == null -> onToast("That file couldn't be read")
                Backup.isOne(text) -> { importText = text; problem = null }
                else -> { onImportJson(text); onDismiss() }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text("Back up or move settings", color = TextBright, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ShTabs(listOf("Back up", "Share", "Import"), page) { page = it; password = ""; again = ""; problem = null }
                if (page == 0) {
                    Text(
                        "Saves your servers, every login, alert settings, and known plates and people to a file that only opens with a password.",
                        color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp,
                    )
                    ShField("Password", password, { password = it }, secret = true)
                    ShField("The same password again", again, { again = it }, secret = true)
                    Text(
                        when {
                            password.isEmpty() -> "At least ${Backup.MIN_PASSWORD} characters. If you forget it, nobody can open the backup."
                            password.length < Backup.MIN_PASSWORD -> "${Backup.MIN_PASSWORD - password.length} more characters needed."
                            again.isNotEmpty() && again != password -> "The two passwords aren't the same."
                            else -> "If you forget it, nobody can open the backup."
                        },
                        color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp,
                    )
                    Text("Photos, client certificates and accepted certificates aren't in it.", color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp)
                    ShButton(
                        "Save the backup", { onBackup(password); onDismiss() }, Modifier.fillMaxWidth(), ShVariant.Primary,
                        enabled = password.length >= Backup.MIN_PASSWORD && password == again,
                    )
                } else if (page == 1) {
                    SettingSwitch(
                        "Include logins",
                        if (withLogins) "Not protected by a password. Anyone who gets it can use your passwords and Home Assistant token."
                        else "Passwords and tokens are left out.",
                        withLogins,
                    ) { withLogins = it }
                    SettingSwitch("Include known plates and people", "Names and number plates, without the photos.", withKnown) { withKnown = it }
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
                            val clip = ClipData.newPlainText("FrigView settings", export())
                            // Keeps logins out of the preview Android shows after copying. Older versions ignore it.
                            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                            onToast("Copied")
                        }, Modifier.weight(1f), icon = Icons.Outlined.ContentCopy)
                        ShButton("Share", {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, export())
                            }
                            context.startActivity(Intent.createChooser(send, "Share settings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }, Modifier.weight(1f), icon = Icons.Outlined.Share)
                    }
                } else {
                    ShButton("Choose a file", { pickFile.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth())
                    if (locked) {
                        Text("This backup has a password.", color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        ShField("Password", password, { password = it; problem = null }, secret = true)
                    } else {
                        ShField("Settings text", importText, { importText = it }, singleLine = false, minLines = 4, maxLines = 6)
                    }
                    problem?.let { Text(it, color = AlarmRed, fontSize = 13.sp) }
                    Text("This replaces your servers and alert settings. A file with only camera passwords leaves the rest alone.", color = TextMuted, fontSize = 13.sp)
                    ShButton(
                        if (opening) "Opening" else "Import",
                        {
                            if (!locked) { onImportJson(importText); onDismiss() }
                            else scope.launch {
                                opening = true
                                val opened = withContext(Dispatchers.Default) { runCatching { Backup.unlock(importText, password) } }
                                opening = false
                                opened.onSuccess { onImportJson(it); onDismiss() }.onFailure { problem = it.message }
                            }
                        },
                        Modifier.fillMaxWidth(), ShVariant.Primary,
                        enabled = importText.isNotBlank() && !opening && (!locked || password.isNotEmpty()),
                    )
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
