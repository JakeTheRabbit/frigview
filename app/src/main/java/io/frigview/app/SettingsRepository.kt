package io.frigview.app

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.io.File

object SettingsRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private lateinit var appContext: Context
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        // Receivers call this too. The app has already loaded by then, so don't reload over live state.
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        val file = settingsFile()
        if (file.exists()) {
            runCatching {
                val loaded = json.decodeFromString<AppSettings>(file.readText())
                val safe = if (loaded.sites.isEmpty()) {
                    loaded.copy(sites = listOf(defaultPrimarySite()), activeSiteId = "primary")
                } else loaded
                _settings.value = migrateSettings(safe)
            }
        } else {
            _settings.value = migrateSettings(_settings.value)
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

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val prev = _settings.value
        val next = transform(prev)
        if (next == prev) return
        _settings.value = next
        // Dropping clients also drops logins and the LAN/external choice, so only do it for real changes.
        if (next.sites != prev.sites) NetworkClients.syncSiteConfigs(next.sites)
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

    /** A site that was removed comes back blank, so nothing is ever sent to a different site instead. */
    fun siteConfig(siteId: String): SiteConfig =
        _settings.value.siteById(siteId) ?: SiteConfig(id = siteId, name = "Removed")

    /**
     * Exports a portable JSON config (excluding ephemeral pending alerts and local file signatures)
     * suitable for QR code sharing or JSON backup. Passwords and tokens are left out unless asked for.
     */
    fun exportConfigJson(compact: Boolean = false, includeSecrets: Boolean = false): String {
        val cur = _settings.value
        val portable = cur.copy(
            sites = cur.sites.map { (if (includeSecrets) it else it.withoutSecrets()).copy(clientCertPath = "", clientCertPassword = "") },
            pendingAlerts = emptyList(),
            allowedCars = cur.allowedCars.map { it.copy(imagePath = "") },
        )
        val serializer = if (compact) Json { ignoreUnknownKeys = true; encodeDefaults = false } else json
        return serializer.encodeToString(portable)
    }

    fun importConfigJson(raw: String): Result<Int> = runCatching {
        val root = json.parseToJsonElement(raw.trim()).jsonObject
        withCameraPasswords(settings.value.sites, root)?.let { sites ->
            update { it.copy(sites = sites) }
            return@runCatching sites.size
        }
        val parsed = migrateSettings(json.decodeFromJsonElement<AppSettings>(xgViewToFrigView(root)))
        if (parsed.sites.none { it.hasAnyUrl() }) error("No Frigate servers in config")
        update { cur ->
            cur.copy(
                sites = parsed.sites.map { it.keepingSecretsOf(cur.siteById(it.id)) },
                activeSiteId = parsed.activeSite().id,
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

    fun importCarPhoto(uri: Uri, label: String, plate: String, siteId: String): AllowedCar? {
        val bytes = runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.recycle() ?: return null
        val id = "car-${System.currentTimeMillis()}"
        val dest = File(allowedCarsDir(), "$id.jpg")
        dest.writeBytes(bytes)
        val entry = AllowedCar(
            id = id,
            label = label.ifBlank { normalizePlate(plate) },
            plate = normalizePlate(plate),
            siteId = siteId,
            isParked = false,
            imagePath = dest.absolutePath,
            entityType = "vehicle",
            notifyOnMatch = false,
        )
        update { it.copy(allowedCars = it.allowedCars + entry) }
        return entry
    }
}
