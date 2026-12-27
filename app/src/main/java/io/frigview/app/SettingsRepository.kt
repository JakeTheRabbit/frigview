package io.frigview.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object SettingsRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private lateinit var appContext: Context
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        appContext = context.applicationContext
        val file = settingsFile()
        if (file.exists()) {
            runCatching {
                val loaded = json.decodeFromString<AppSettings>(file.readText())
                val safe = if (loaded.sites.isEmpty()) {
                    loaded.copy(sites = listOf(defaultPrimarySite()), activeSiteId = "primary")
                } else loaded
                _settings.value = safe
            }
        } else {
            save(_settings.value)
        }
        NetworkClients.syncSiteConfigs(_settings.value.sites)
    }

    private fun settingsFile(): File = File(appContext.filesDir, "frigview_settings.json")
    fun allowedCarsDir(): File = File(appContext.filesDir, "allowed_cars").apply { mkdirs() }
    fun alertThumbsDir(): File = File(appContext.filesDir, "alert_thumbs").apply { mkdirs() }
    fun clientCertsDir(): File = File(appContext.filesDir, "client_certs").apply { mkdirs() }

    fun importClientCert(uri: Uri, siteId: String): Result<String> = runCatching {
        val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Could not read certificate file")
        if (bytes.isEmpty()) error("Certificate file is empty")
        val safeId = siteId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "site" }
        val dest = File(clientCertsDir(), "$safeId.p12")
        dest.writeBytes(bytes)
        dest.absolutePath
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        NetworkClients.syncSiteConfigs(next.sites)
        save(next)
    }

    private fun save(s: AppSettings) {
        if (!::appContext.isInitialized) return
        runCatching {
            val f = settingsFile()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(json.encodeToString(s))
            tmp.renameTo(f)
        }
    }

    fun siteConfig(siteId: String): SiteConfig =
        _settings.value.siteById(siteId) ?: _settings.value.activeSite()

    /**
     * Exports a portable JSON config (excluding ephemeral pending alerts and local file signatures)
     * suitable for QR code sharing or JSON backup.
     */
    fun exportConfigJson(compact: Boolean = false): String {
        val cur = _settings.value
        val portable = cur.copy(
            sites = cur.sites.map { it.copy(clientCertPath = "", clientCertPassword = "") },
            pendingAlerts = emptyList(),
            allowedCars = cur.allowedCars.map { it.copy(imagePath = "", signature = null) },
        )
        val serializer = if (compact) Json { ignoreUnknownKeys = true; encodeDefaults = false } else json
        return serializer.encodeToString(portable)
    }

    fun importConfigJson(raw: String): Result<Int> = runCatching {
        val parsed = json.decodeFromString<AppSettings>(raw.trim())
        if (parsed.sites.isEmpty()) error("No Frigate instances in config")
        update { cur ->
            cur.copy(
                sites = parsed.sites,
                activeSiteId = parsed.sites.first().id,
                gridColumns = parsed.gridColumns,
                autoBringActiveToTop = parsed.autoBringActiveToTop,
                notifPrefs = parsed.notifPrefs,
                allowedPlates = (cur.allowedPlates + parsed.allowedPlates).distinctBy { normalizePlate(it.plate) },
                favoriteCameras = parsed.favoriteCameras,
                customCameraOrder = parsed.customCameraOrder,
            )
        }
        parsed.sites.size
    }

    fun importCarPhoto(uri: Uri, label: String, siteId: String): AllowedCar? {
        val bytes = runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val sig = computeBitmapSignature(bmp)
        bmp.recycle()
        val id = "car-${System.currentTimeMillis()}"
        val dest = File(allowedCarsDir(), "$id.jpg")
        dest.writeBytes(bytes)
        val entry = AllowedCar(
            id = id,
            label = label.ifBlank { "Allowed Car" },
            siteId = siteId,
            isParked = false,
            imagePath = dest.absolutePath,
            signature = sig,
            entityType = "vehicle",
            notifyOnMatch = false,
        )
        update { it.copy(allowedCars = it.allowedCars + entry) }
        return entry
    }

    /**
     * Matches an incoming vehicle or person event against known/labeled entities
     * (plates, sub-labels, parked boxes, and visual signatures), returning both
     * the friendly label and whether the user wants to be notified on match.
     */
    fun matchKnownEntity(
        siteId: String,
        camera: String,
        isPerson: Boolean,
        plate: String?,
        subLabel: String?,
        description: String?,
        boxNorm: List<Float>?,
        thumbSig: List<Float>?,
    ): KnownEntityMatch? {
        val s = _settings.value
        val nPlate = plate?.let(::normalizePlate)
        val nSub = subLabel?.let(::normalizePlate)
        val nDesc = description?.let(::normalizePlate)

        if (!isPerson) {
            for (ap in s.allowedPlates) {
                val t = normalizePlate(ap.plate)
                if (t.isEmpty()) continue
                val tLbl = normalizePlate(ap.label)
                val hit = (nPlate != null && (nPlate == t || nPlate.contains(t))) ||
                    (nSub != null && (nSub == t || (tLbl.isNotEmpty() && nSub == tLbl))) ||
                    (nDesc != null && t.length >= 4 && nDesc.contains(t))
                if (hit) return KnownEntityMatch(ap.label.ifBlank { ap.plate }, ap.notifyOnMatch)
            }
        }

        val wantedType = if (isPerson) "person" else "vehicle"
        val candidates = s.allowedCars.filter { it.entityType == wantedType }

        // 1. Sub-label / plate match
        for (entity in candidates) {
            val ePlate = entity.plate?.let(::normalizePlate)
            val eSub = entity.subLabel?.let(::normalizePlate)
            val eLbl = normalizePlate(entity.label)
            if (!isPerson && !ePlate.isNullOrEmpty() && nPlate != null && (nPlate == ePlate || nPlate.contains(ePlate))) {
                return KnownEntityMatch(entity.label, entity.notifyOnMatch)
            }
            if (nSub != null && ((!eSub.isNullOrEmpty() && nSub == eSub) || (eLbl.isNotEmpty() && nSub == eLbl))) {
                return KnownEntityMatch(entity.label, entity.notifyOnMatch)
            }
        }

        // 2. Parked bounding-box IoU match (vehicles)
        if (!isPerson && boxNorm != null && boxNorm.size == 4) {
            for (car in candidates) {
                if (car.isParked && car.siteId == siteId && car.camera == camera && car.boxNorm != null) {
                    if (boxIou(boxNorm, car.boxNorm) >= 0.40f) {
                        return KnownEntityMatch("Parked: ${car.label}", car.notifyOnMatch)
                    }
                }
            }
        }

        // 3. Visual signature match
        if (thumbSig != null) {
            val threshold = if (isPerson) 0.92f else 0.90f
            for (entity in candidates) {
                val saved = entity.signature ?: continue
                if (signatureSimilarity(thumbSig, saved) >= threshold) {
                    return KnownEntityMatch(entity.label, entity.notifyOnMatch)
                }
            }
        }
        return null
    }
}

fun normalizePlate(s: String): String = s.filter { it.isLetterOrDigit() }.uppercase()

fun boxIou(a: List<Float>, b: List<Float>): Float {
    if (a.size < 4 || b.size < 4) return 0f
    val ix1 = max(a[0], b[0])
    val iy1 = max(a[1], b[1])
    val ix2 = min(a[0] + a[2], b[0] + b[2])
    val iy2 = min(a[1] + a[3], b[1] + b[3])
    val inter = max(0f, ix2 - ix1) * max(0f, iy2 - iy1)
    val union = max(0f, a[2]) * max(0f, a[3]) + max(0f, b[2]) * max(0f, b[3]) - inter
    return if (union <= 1e-6f) 0f else inter / union
}

fun computeBitmapSignature(bitmap: Bitmap): List<Float> {
    val scaled = Bitmap.createScaledBitmap(bitmap, 32, 32, true)
    val grid = 4
    val sums = Array(grid * grid) { FloatArray(3) }
    val counts = IntArray(grid * grid)
    val hist = FloatArray(12)
    for (y in 0 until 32) {
        val gy = (y * grid / 32).coerceIn(0, grid - 1)
        for (x in 0 until 32) {
            val gx = (x * grid / 32).coerceIn(0, grid - 1)
            val px = scaled.getPixel(x, y)
            val r = ((px shr 16) and 0xFF) / 255f
            val g = ((px shr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            val idx = gy * grid + gx
            sums[idx][0] += r
            sums[idx][1] += g
            sums[idx][2] += b
            counts[idx]++
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            val lbin = (luma * 4f).toInt().coerceIn(0, 3)
            val sat = maxOf(r, g, b) - minOf(r, g, b)
            val sbin = when {
                sat < 0.12f -> 0
                r >= g && r >= b -> 1
                else -> 2
            }
            hist[lbin * 3 + sbin] += 1f
        }
    }
    if (scaled !== bitmap) scaled.recycle()
    val sig = ArrayList<Float>(60)
    for (i in 0 until grid * grid) {
        val c = max(1, counts[i]).toFloat()
        sig.add(sums[i][0] / c)
        sig.add(sums[i][1] / c)
        sig.add(sums[i][2] / c)
    }
    for (v in hist) sig.add(v / 1024f)
    return sig
}

fun signatureSimilarity(a: List<Float>, b: List<Float>): Float {
    if (a.size != b.size || a.isEmpty()) return 0f
    var dot = 0f
    var na = 0f
    var nb = 0f
    var l1 = 0f
    for (i in a.indices) {
        dot += a[i] * b[i]
        na += a[i] * a[i]
        nb += b[i] * b[i]
        l1 += abs(a[i] - b[i])
    }
    val cos = if (na > 1e-6f && nb > 1e-6f) (dot / (sqrt(na) * sqrt(nb))).coerceIn(0f, 1f) else 0f
    val l1Sim = (1f - (l1 / a.size) * 2.5f).coerceIn(0f, 1f)
    return 0.55f * cos + 0.45f * l1Sim
}
