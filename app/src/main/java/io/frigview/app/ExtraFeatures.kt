package io.frigview.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.wifi.WifiManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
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
        .setSubtitle("Verify your identity to view cameras & security controls")
        .setAllowedAuthenticators(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
        .build()
    runCatching { prompt.authenticate(info) }.onFailure { onError(it.message ?: "Biometric unavailable") }
}

@Composable
fun BiometricLockOverlay(
    onRequestUnlock: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Fingerprint,
                contentDescription = null,
                tint = AccentCyan,
                modifier = Modifier.size(64.dp),
            )
            Text("FrigView Locked", color = TextBright, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text("Use fingerprint, face, or PIN to unlock", color = TextMuted, fontSize = 13.sp)
            Button(
                onClick = onRequestUnlock,
                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = BgDark),
            ) {
                Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Unlock", fontWeight = FontWeight.Bold)
            }
        }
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

/**
 * Dialog to label an unknown vehicle or person as Known and choose whether to be notified next time.
 */
@Composable
fun MarkKnownEntityDialog(
    title: String,
    isPerson: Boolean,
    defaultLabel: String,
    defaultPlate: String?,
    thumbModel: Any?,
    onDismiss: () -> Unit,
    onConfirm: (label: String, plate: String?, notifyNextTime: Boolean) -> Unit,
) {
    var label by remember { mutableStateOf(defaultLabel) }
    var plate by remember { mutableStateOf(defaultPlate.orEmpty()) }
    var notifyNextTime by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF161B26),
        shape = RoundedCornerShape(18.dp),
        title = {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(text = title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Syncs to Frigate", color = UniFiBlueSoft, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (thumbModel != null) {
                    AsyncImage(
                        model = thumbModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(130.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black),
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(if (isPerson) "Person Name / Label (e.g. Postie, Ben)" else "Vehicle Label (e.g. Dave's Ute, Courier)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isPerson) {
                    OutlinedTextField(
                        value = plate,
                        onValueChange = { plate = it },
                        label = { Text("License Plate (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(CardDark)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (notifyNextTime) "Notify me next time" else "Don't notify next time (Quiet)",
                            color = TextBright,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                        Text(
                            text = if (notifyNextTime) "Alerts will still fire using this custom label"
                            else "Future detections of this ${if (isPerson) "person" else "vehicle"} will be silenced",
                            color = TextMuted,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(checked = notifyNextTime, onCheckedChange = { notifyNextTime = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanLabel = label.trim().ifBlank { if (isPerson) "Known Person" else "Known Vehicle" }
                    onConfirm(cleanLabel, plate.trim().takeIf { it.isNotBlank() }, notifyNextTime)
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color.White),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Save Known", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = TextMuted) }
        },
    )
}

/**
 * Config Export (QR Code + JSON Share/Copy) & Import dialog.
 */
@Composable
fun ConfigExportImportDialog(
    onImportJson: (String) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val compactJson = remember { SettingsRepository.exportConfigJson(compact = true) }
    val prettyJson = remember { SettingsRepository.exportConfigJson(compact = false) }
    val qrBitmap = remember(compactJson) {
        if (compactJson.length <= 2400) generateQrBitmap(compactJson, 480) else null
    }
    var importText by remember { mutableStateOf("") }
    var showImport by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text("Backup / Share Config (QR & JSON)", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !showImport, onClick = { showImport = false }, label = { Text("Export") })
                    FilterChip(selected = showImport, onClick = { showImport = true }, label = { Text("Import JSON") })
                }
                if (!showImport) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Config QR Code",
                            modifier = Modifier
                                .size(200.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White)
                                .padding(6.dp),
                        )
                    } else {
                        Text("Config is too large for a single QR code — use Copy or Share JSON below.", color = TextMuted, fontSize = 12.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = {
                            clipboard.setText(AnnotatedString(prettyJson))
                            onToast("Config JSON copied to clipboard")
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy JSON", fontSize = 12.sp)
                        }
                        FilledTonalButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, prettyJson)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(Intent.createChooser(send, "Share FrigView Config").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Share", fontSize = 12.sp)
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it },
                        label = { Text("Paste exported FrigView JSON") },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            onImportJson(importText)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Import & Apply") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = AccentCyan) } },
    )
}

/**
 * Frigate System Health & Storage Dashboard card.
 */
@Composable
fun FrigateHealthCard(
    siteName: String,
    stats: FrigateStats?,
    onRefresh: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = PanelDark), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("System Health · $siteName", color = AccentCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                IconButton(onClick = onRefresh, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh stats", tint = TextMuted, modifier = Modifier.size(18.dp))
                }
            }
            if (stats == null) {
                Text("Tap refresh to load /api/stats from Frigate.", color = TextMuted, fontSize = 12.sp)
            } else {
                if (stats.detectorInferenceMs.isNotEmpty()) {
                    val detText = stats.detectorInferenceMs.entries.joinToString(" · ") { (k, v) ->
                        "$k: ${String.format(Locale.US, "%.1f ms", v)}"
                    }
                    Text("Detectors: $detText", color = LiveGreen, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                if (stats.storageFreeGb != null && stats.storageTotalGb != null) {
                    val used = stats.storageUsedGb ?: (stats.storageTotalGb - stats.storageFreeGb)
                    val pct = if (stats.storageTotalGb > 0) (used / stats.storageTotalGb).toFloat().coerceIn(0f, 1f) else 0f
                    Text(
                        text = String.format(Locale.US, "Storage: %.1f GB free / %.1f GB total", stats.storageFreeGb, stats.storageTotalGb),
                        color = TextBright,
                        fontSize = 12.sp,
                    )
                    LinearProgressIndicator(
                        progress = { pct },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        color = if (pct > 0.9f) AlarmRed else AccentCyan,
                        trackColor = CardDark,
                    )
                }
                val totalCams = stats.cameraFps.size
                val offline = stats.offlineCameras
                Text(
                    text = if (offline.isEmpty()) "All $totalCams cameras online"
                    else "${offline.size} offline: ${offline.joinToString(", ") { friendlyCameraName(it) }}",
                    color = if (offline.isEmpty()) LiveGreen else AlarmRed,
                    fontSize = 12.sp,
                    fontWeight = if (offline.isEmpty()) FontWeight.Normal else FontWeight.Bold,
                )
            }
        }
    }
}
