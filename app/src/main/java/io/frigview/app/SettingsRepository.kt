package io.frigview.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
object SettingsRepository {
    private val exportJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val saveDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val saveScope = CoroutineScope(SupervisorJob() + saveDispatcher)
    private val pendingSaves = Channel<AppSettings>(Channel.CONFLATED)

    private lateinit var appContext: Context
    private lateinit var store: SettingsStore
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)

    /** Something went wrong with loading or saving. Stays until the user has dismissed it. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _locked = MutableStateFlow(false)

    /** The settings are there but can't be read for now. Until they can, nothing is changed or saved. */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    fun dismissProblem() {
        _problem.value = null
    }

    init {
        saveScope.launch {
            for (snapshot in pendingSaves) write(snapshot)
        }
    }

    @Synchronized
    fun init(context: Context) {
        // Receivers call this too. The app has already loaded by then, so don't reload over live state.
        if (::appContext.isInitialized) return
        val app = context.applicationContext
        store = SettingsStore(app.filesDir, Sealer.forThisPhone())
        appContext = app
        takeOver(store.load())
    }

    private fun takeOver(loaded: SettingsStore.Loaded) {
        _problem.value = loaded.problem
        _settings.value = (loaded.settings?.let(::migrateSettings) ?: AppSettings(settingsVersion = SETTINGS_VERSION)).sane()
        NetworkClients.syncSiteConfigs(_settings.value.sites)
        _locked.value = store.locked
        if (store.locked) return
        if (_settings.value != loaded.settings) enqueueSave(_settings.value)
        if (loaded.settings != null) saveScope.launch { deleteLeftoverFiles() }
    }

    /** Tries again if the settings couldn't be read. True once they are here. Not for the main thread. */
    @Synchronized
    fun unlock(): Boolean {
        if (!::appContext.isInitialized) return false
        if (_locked.value) takeOver(store.load())
        return !_locked.value
    }

    /** Gives up on settings that can't be read, and begins with empty ones. There is no way back. */
    @Synchronized
    fun startAgain(): Boolean {
        if (!_locked.value) return true
        return runCatching {
            Sealer.forgetKey()
            store.startAgain()
            takeOver(store.load())
            // Pictures and certificates of the old settings.
            deleteLeftoverFiles()
        }.isSuccess && !_locked.value
    }

    fun allowedCarsDir(): File = File(appContext.filesDir, "allowed_cars").apply { mkdirs() }
    fun alertThumbsDir(): File = File(appContext.filesDir, "alert_thumbs").apply { mkdirs() }
    fun clientCertsDir(): File = File(appContext.filesDir, "client_certs").apply { mkdirs() }

    /** Certificates and photos no setting mentions any more, such as from an edit that was never saved. */
    private fun deleteLeftoverFiles() {
        val s = _settings.value
        val used = (s.sites.map { it.clientCertPath } + s.allowedCars.map { it.imagePath }).toSet()
        for (dir in listOf(clientCertsDir(), allowedCarsDir())) {
            dir.listFiles()?.filter { it.absolutePath !in used }?.forEach { it.delete() }
        }
        tidyAlertPictures()
    }

    /** Deletes the pictures of alerts that are gone. */
    fun tidyAlertPictures() {
        if (!::appContext.isInitialized || _locked.value) return
        val now = System.currentTimeMillis()
        val files = alertThumbsDir().listFiles().orEmpty()
        val leftover = leftoverPictures(files.associate { it.name to now - it.lastModified() }, _settings.value)
        files.filter { it.name in leftover }.forEach { it.delete() }
    }

    /** Deletes a photo or certificate of ours. Paths from elsewhere are left alone. */
    fun deleteOwnFile(path: String) {
        val file = File(path)
        val folder = file.parentFile ?: return
        if (folder in listOf(allowedCarsDir(), clientCertsDir(), alertThumbsDir())) file.delete()
    }

    /** Puts the certificate next to the one in use, which stays until the edit is saved. */
    suspend fun importClientCert(uri: Uri, siteId: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readAtMost(1024 * 1024) }
                ?: error("Could not read certificate file")
            if (bytes.isEmpty()) error("Certificate file is empty")
            val safeId = siteId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "site" }
            val dest = File(clientCertsDir(), "$safeId-${System.currentTimeMillis()}.p12")
            dest.writeBytes(bytes)
            dest.absolutePath
        }
    }

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        if (_locked.value) return
        val prev = _settings.value
        val next = transform(prev)
        if (next == prev) return
        _settings.value = next
        // Dropping clients also drops logins and the LAN/external choice, so only do it for real changes.
        if (next.sites != prev.sites) NetworkClients.syncSiteConfigs(next.sites)
        enqueueSave(next)
    }

    private fun enqueueSave(s: AppSettings) {
        if (!::appContext.isInitialized || _locked.value) return
        pendingSaves.trySend(s)
    }

    /** Waits until everything is on disk, for a BroadcastReceiver about to finish. False if it isn't. */
    fun flushPendingSaves(timeoutMs: Long = 2000L): Boolean {
        if (!::appContext.isInitialized || _locked.value) return false
        val latch = CountDownLatch(1)
        var saved = false
        saveScope.launch {
            saved = write(_settings.value)
            latch.countDown()
        }
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS) && saved
    }

    private fun write(s: AppSettings): Boolean {
        val saved = store.save(s).isSuccess
        if (!saved) _problem.value = _problem.value ?: SettingsStore.SAVE_FAILED
        else if (_problem.value == SettingsStore.SAVE_FAILED) _problem.value = null
        return saved
    }

    /** A site that was removed comes back blank, so nothing is ever sent to a different site instead. */
    fun siteConfig(siteId: String): SiteConfig =
        _settings.value.siteById(siteId) ?: SiteConfig(id = siteId, name = "Removed")

    /** For a QR code or a file. Logins, and known plates and people, are left out unless asked for. */
    fun exportConfigJson(compact: Boolean = false, includeSecrets: Boolean = false, includeKnown: Boolean = false): String {
        val portable = portableSettings(_settings.value, includeSecrets, includeKnown)
        val serializer = if (compact) Json { ignoreUnknownKeys = true; encodeDefaults = false } else exportJson
        return serializer.encodeToString(portable)
    }

    suspend fun importConfigJson(raw: String): Result<Int> = withContext(Dispatchers.Default) {
        runCatching {
            if (raw.length > MAX_IMPORT) throw BadConfig("That file is too big to be a FrigView config")
            // Checked in full first, so a bad config changes nothing.
            mergeImport(_settings.value, raw)
            update { mergeImport(it, raw) }
            _settings.value.sites.size
        }
    }

    suspend fun readImportFile(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching { appContext.contentResolver.openInputStream(uri)?.use { it.readAtMost(MAX_IMPORT).decodeToString() } }.getOrNull()
    }

    suspend fun importCarPhoto(uri: Uri, label: String, plate: String, siteId: String): AllowedCar? = withContext(Dispatchers.IO) {
        val id = "car-${System.currentTimeMillis()}"
        val dest = File(allowedCarsDir(), "$id.jpg")
        runCatching {
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readAtMost(30 * 1024 * 1024) } ?: return@withContext null
            val picture = decodeSmall(bytes, 1024)?.let { upright(it, bytes) } ?: return@withContext null
            // Written out again rather than copied, which also leaves the photo's location behind.
            dest.outputStream().use { check(picture.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
        }.onFailure {
            dest.delete()
            return@withContext null
        }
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
        entry
    }

    /** Phones often save a photo lying on its side, with a note in the file on how to turn it. */
    private fun upright(picture: Bitmap, file: ByteArray): Bitmap {
        val note = runCatching { ExifInterface(file.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)
        val turn = when (note) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return picture
        }
        return Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, Matrix().apply { postRotate(turn) }, true)
    }

    private const val MAX_IMPORT = 2 * 1024 * 1024
}

/** Decodes a picture at roughly [maxSide] pixels, without ever holding the full size in memory. */
fun decodeSmall(bytes: ByteArray, maxSide: Int): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    var sample = 1
    while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
