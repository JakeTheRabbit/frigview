@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package io.frigview.app

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.test.InstrumentationTestCase
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * What only a real Android can show: its key store, notifications, gallery and app lifecycle.
 * The only server is a fake Frigate inside the test. Runs on an emulator only, since it wipes FrigView's settings.
 */
class OnDeviceTest : InstrumentationTestCase() {
    private lateinit var app: Context
    private lateinit var frigate: MockWebServer
    private val events = CopyOnWriteArrayList<String>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private val pictures = AtomicInteger()
    private var screen: Activity? = null

    override fun setUp() {
        super.setUp()
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "Only for emulators: this wipes FrigView's settings" }
        app = instrumentation.targetContext.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        frigate = MockWebServer().apply {
            dispatcher = FakeFrigate()
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
    }

    override fun tearDown() {
        AlertMonitorService.syncRunning(app, false)
        screen?.let { a -> instrumentation.runOnMainSync { a.finishAndRemoveTask() } }
        SettingsRepository.update { AppSettings() }
        SettingsRepository.flushPendingSaves()
        notifications().cancelAll()
        sockets.forEach { it.close(1000, null) }
        frigate.shutdown()
        super.tearDown()
    }

    fun testLoginsAreEncryptedWithThePhonesOwnKey() {
        val dir = emptyDir()
        val mine = settings { it.copy(username = "sam", password = "hunter2-secret") }
        SettingsStore(dir, Sealer.forThisPhone()).save(mine).getOrThrow()

        val onDisk = dir.listFiles()!!.single().readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(onDisk.contains("hunter2-secret") || onDisk.contains("sam"))
        assertEquals(mine, SettingsStore(dir, Sealer.forThisPhone()).load().settings)
    }

    fun testDamagedSettingsFallBackToTheCopyBefore() {
        val dir = emptyDir()
        val store = SettingsStore(dir, Sealer.forThisPhone())
        store.save(settings { it.copy(name = "First") }).getOrThrow()
        store.save(settings { it.copy(name = "Second") }).getOrThrow()
        File(dir, "frigview_settings.enc").apply { writeBytes(readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() }) }

        val loaded = SettingsStore(dir, Sealer.forThisPhone()).load()
        assertEquals("First", loaded.settings?.sites?.single()?.name)
        assertNotNull(loaded.problem)
    }

    fun testOpensWithAnAddressThatCannotWork() {
        for (bad in listOf("http://192.168.1.50:99999", "http://my server")) {
            use(settings { it.copy(baseUrl = bad, haUrl = bad, haToken = "token") }.copy(notifPrefs = NotificationPrefs(enabled = true)))
            open()
            waitFor("the app to show with $bad") { onScreen("Live") }
            SystemClock.sleep(2_000)
            assertTrue(onScreen("Live"))
            close()
        }
    }

    fun testCamerasStopWhenTheAppIsHiddenAndComeBack() {
        use(settings().copy(ecoMode = true))
        open()
        waitFor("the camera to show") { onScreen("Driveway") }
        val before = pictures.get()
        waitFor("fresh pictures to keep coming") { pictures.get() >= before + 2 }

        instrumentation.runOnMainSync { screen!!.moveTaskToBack(true) }
        SystemClock.sleep(4_000)
        val hidden = pictures.get()
        SystemClock.sleep(8_000)
        assertEquals("Pictures fetched while hidden", hidden, pictures.get())

        app.startActivity(launch())
        waitFor("pictures after coming back") { pictures.get() > hidden }
    }

    fun testAppLockHidesTheCameras() {
        use(settings().copy(ecoMode = true, biometricLockEnabled = true))
        open()
        waitFor("the lock") { onScreen("FrigView is locked") }
        SystemClock.sleep(2_000)
        assertFalse(onScreen("Driveway"))
        assertEquals("Pictures fetched while locked", 0, pictures.get())
    }

    fun testNewEventAlertsOnceAndOldOnesDoNot() {
        events += event("old", "driveway", secondsAgo = 60)
        use(watching())
        AlertMonitorService.syncRunning(app, true)
        waitFor("the live connection") { sockets.isNotEmpty() && SettingsRepository.settings.value.alertProgress.isNotEmpty() }
        assertEquals(emptyList<String>(), alerts().map { it.title() })

        happens("new", "driveway")
        waitFor("the alert") { alerts().isNotEmpty() }
        happens("new", "driveway", again = true)
        SystemClock.sleep(3_000)
        assertEquals(listOf("Person at Driveway"), alerts().map { it.title() })
        assertEquals(1, SettingsRepository.settings.value.pendingAlerts.size)
        assertEquals(listOf("Silence", "Lights on"), alerts().single().actions.map { it.title.toString() })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) assertTrue(alerts().single().actions[1].isAuthenticationRequired)
    }

    fun testAppLockKeepsDetailsOutOfNotifications() {
        use(watching().copy(biometricLockEnabled = true))
        AlertMonitorService.syncRunning(app, true)
        waitFor("the live connection") { sockets.isNotEmpty() && SettingsRepository.settings.value.alertProgress.isNotEmpty() }
        happens("new", "driveway")
        waitFor("the alert") { alerts().isNotEmpty() }

        val alert = alerts().single()
        assertEquals("Person seen", alert.title())
        assertNull(alert.getLargeIcon())
        assertEquals(listOf("Silence"), alert.actions.map { it.title.toString() })
    }

    fun testPhotoLandsInTheGallery() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val site = settings { it.copy(name = "Test ${System.nanoTime()}") }.sites.single()
        val said = runBlocking { MediaSaver.saveSnapshotToGallery(app, site, "driveway") }
        assertEquals("Saved to Pictures/FrigView", said)

        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val mine = "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?" to arrayOf("%${site.name.substringAfter(' ')}%")
        app.contentResolver.query(images, arrayOf(MediaStore.MediaColumns.SIZE), mine.first, mine.second, null)!!.use {
            assertEquals(1, it.count)
            it.moveToFirst()
            assertTrue(it.getLong(0) > 0)
        }
        assertEquals(1, app.contentResolver.delete(images, mine.first, mine.second))
    }

    // --- the fake Frigate

    private inner class FakeFrigate : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            return when {
                path == "/ws" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        sockets += webSocket
                    }
                })
                path == "/api/version" -> MockResponse().setBody("0.15.0")
                path == "/api/config" -> MockResponse().setBody("""{"cameras":{"driveway":{"enabled":true}},"camera_groups":{"outside":{"cameras":["driveway"]}}}""")
                path == "/api/events" -> MockResponse().setBody(events.joinToString(",", "[", "]"))
                path.endsWith(".jpg") -> {
                    if (path.endsWith("/latest.jpg")) pictures.incrementAndGet()
                    MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(jpeg))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private val jpeg = ByteArrayOutputStream().also {
        Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()

    private fun event(id: String, camera: String, secondsAgo: Int = 0) =
        """{"id":"$id","camera":"$camera","label":"person","start_time":${System.currentTimeMillis() / 1000.0 - secondsAgo},"end_time":null,"zones":[],"has_clip":true,"has_snapshot":true}"""

    private fun happens(id: String, camera: String, again: Boolean = false) {
        if (!again) events += event(id, camera)
        val payload = """{\"type\":\"${if (again) "update" else "new"}\",\"after\":{\"id\":\"$id\",\"camera\":\"$camera\",\"label\":\"person\"}}"""
        sockets.forEach { it.send("""{"topic":"events","payload":"$payload"}""") }
    }

    // --- the app

    private fun settings(change: (SiteConfig) -> SiteConfig = { it }) =
        AppSettings(sites = listOf(change(defaultPrimarySite().copy(baseUrl = "http://127.0.0.1:${frigate.port}"))))

    private fun watching() = settings { it.copy(haUrl = "http://127.0.0.1:1", haToken = "token", floodlightsEntity = "light.flood") }
        .copy(notifPrefs = NotificationPrefs(enabled = true))

    private fun use(s: AppSettings) = SettingsRepository.update { s.copy(settingsVersion = it.settingsVersion) }

    private fun emptyDir() = File(app.cacheDir, "test-settings").apply { deleteRecursively(); mkdirs() }

    private fun launch() = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun open() {
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        app.startActivity(launch())
        screen = instrumentation.waitForMonitorWithTimeout(monitor, 15_000)
        instrumentation.removeMonitor(monitor)
        assertNotNull("The app didn't open", screen)
    }

    private fun close() {
        val a = screen!!
        instrumentation.runOnMainSync { a.finishAndRemoveTask() }
        waitFor("the app to close") { a.isDestroyed }
        screen = null
    }

    private fun onScreen(text: String): Boolean {
        fun AccessibilityNodeInfo.has(): Boolean =
            this.text?.contains(text) == true || contentDescription?.contains(text) == true ||
                (0 until childCount).any { getChild(it)?.has() == true }
        return instrumentation.uiAutomation.rootInActiveWindow?.has() == true
    }

    private fun notifications() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun alerts(): List<Notification> =
        notifications().activeNotifications.filter { it.id != AlertMonitorService.NOTIF_MONITOR_ID && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }.map { it.notification }

    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    private fun waitFor(what: String, timeoutMs: Long = 20_000, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!done()) {
            if (SystemClock.elapsedRealtime() > end) fail("Waited in vain for $what")
            SystemClock.sleep(200)
        }
    }
}
