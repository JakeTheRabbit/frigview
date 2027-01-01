package io.frigview.app

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.SecretKeySpec

/** Keeping, sharing and taking over settings, without losing or leaking any. */
class SettingsTest {
    @get:Rule val folder = TemporaryFolder()

    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private fun store(sealer: Sealer = Sealer { key }) = SettingsStore(folder.root, sealer)
    private fun file(name: String) = File(folder.root, name)
    private fun settings(name: String) = AppSettings(settingsVersion = SETTINGS_VERSION, sites = listOf(SiteConfig("a", name, password = "SECRET")), activeSiteId = "a")
    private val json = Json { encodeDefaults = true }

    // ---- the file on the phone

    @Test fun whatIsSavedComesBackAndCannotBeRead() {
        assertNull(store().load().settings)
        store().save(settings("Home")).getOrThrow()
        val loaded = store().load()
        assertEquals(settings("Home") to null, loaded.settings to loaded.problem)
        folder.root.walk().filter { it.isFile }.forEach { assertFalse(it.name, "SECRET" in it.readBytes().decodeToString()) }
    }

    @Test fun sealingNoticesAnyChange() {
        val sealer = Sealer { key }
        val sealed = sealer.seal("hello".toByteArray())
        assertArrayEquals("hello".toByteArray(), sealer.open(sealed))
        assertFalse(sealed.contentEquals(sealer.seal("hello".toByteArray())))
        for (i in sealed.indices) {
            val broken = sealed.copyOf().also { it[i] = (it[i] + 1).toByte() }
            assertTrue("byte $i", runCatching { sealer.open(broken) }.isFailure)
        }
        for (n in sealed.indices) assertTrue(runCatching { sealer.open(sealed.copyOf(n)) }.isFailure)
    }

    @Test fun aDamagedFileFallsBackToTheOneBeforeAndIsKept() {
        store().save(settings("Old")).getOrThrow()
        store().save(settings("New")).getOrThrow()
        file("frigview_settings.enc").writeText("rubbish")
        val loaded = store().load()
        assertEquals("Old", loaded.settings!!.sites.single().name)
        assertNotNull(loaded.problem)
        assertEquals("rubbish", file("frigview_settings.damaged").readText())
    }

    @Test fun withBothDamagedTheUserIsTold() {
        store().save(settings("Old")).getOrThrow()
        store().save(settings("New")).getOrThrow()
        file("frigview_settings.enc").writeText("rubbish")
        file("frigview_settings.enc.bak").writeBytes(ByteArray(0))
        val loaded = store().load()
        assertNull(loaded.settings)
        assertNotNull(loaded.problem)
        // The newest one is the one worth rescuing.
        assertEquals(setOf("rubbish", ""), folder.root.listFiles()!!.filter { "damaged" in it.name }.map { it.readText() }.toSet())
    }

    @Test fun aKeyStoreThatIsBusyNeverCostsTheSettings() {
        store().save(settings("Home")).getOrThrow()
        val before = file("frigview_settings.enc").readBytes()
        val stuck = store(Sealer { throw KeyStoreException("busy") })
        assertNotNull(stuck.load().problem)
        assertTrue(stuck.save(AppSettings()).isFailure)
        assertArrayEquals(before, file("frigview_settings.enc").readBytes())
        assertEquals(settings("Home"), store().load().settings)
    }

    @Test fun aKeyStoreThatFailsHalfwayIsNotDamage() {
        store().save(settings("Old")).getOrThrow()
        store().save(settings("New")).getOrThrow()
        // How Android reports trouble in the key store during decryption.
        val failing = store(Sealer { throw IllegalBlockSizeException().apply { initCause(KeyStoreException("busy")) } })
        val loaded = failing.load()
        assertNull(loaded.settings)
        assertNotNull(loaded.problem)
        assertTrue(failing.save(AppSettings()).isFailure)
        assertEquals("New", store().load().settings!!.sites.single().name)
    }

    @Test fun aLockedStoreOpensOnceTheKeyIsBack() {
        store().save(settings("Home")).getOrThrow()
        var ready = false
        val store = store(Sealer { if (ready) key else throw KeyStoreException("busy") })
        assertNull(store.load().settings)
        assertTrue(store.locked)
        assertNull(store.load().settings)
        ready = true
        assertEquals(settings("Home"), store.load().settings)
        assertFalse(store.locked)
        assertTrue(store.save(settings("Shed")).isSuccess)
    }

    @Test fun startingAgainSetsTheLockedFilesAside() {
        store().save(settings("Old")).getOrThrow()
        store().save(settings("New")).getOrThrow()
        var ready = false
        val store = store(Sealer { if (ready) key else throw KeyStoreException("gone") })
        store.load()
        store.startAgain()
        ready = true
        val fresh = store.load()
        assertEquals(null to null, fresh.settings to fresh.problem)
        assertTrue(store.save(settings("Fresh")).isSuccess)
        assertEquals("Fresh", store().load().settings!!.sites.single().name)
    }

    @Test fun theOldReadableFileIsSealedAndRemoved() {
        file("frigview_settings.json").writeText(json.encodeToString(settings("Home")))
        assertEquals(settings("Home"), store().load().settings)
        assertFalse(file("frigview_settings.json").exists())
        assertEquals(settings("Home"), store().load().settings)
    }

    @Test fun theOldFileStaysWhenItCannotBeSealed() {
        file("frigview_settings.json").writeText(json.encodeToString(settings("Home")))
        val loaded = store(Sealer { throw KeyStoreException("none") }).load()
        assertEquals(settings("Home") to SettingsStore.SAVE_FAILED, loaded.settings to loaded.problem)
        assertTrue(file("frigview_settings.json").exists())
    }

    @Test fun aDamagedOldFileIsKeptWithoutItsPasswordsShowing() {
        file("frigview_settings.json").writeText("""{"sites":[{"password":"SECRET" """)
        assertNotNull(store().load().problem)
        assertFalse(file("frigview_settings.json").exists())
        assertTrue("SECRET" in Sealer { key }.open(file("frigview_settings.damaged").readBytes()).decodeToString())
    }

    // ---- what goes into an export

    private val loaded = AppSettings(
        settingsVersion = SETTINGS_VERSION,
        sites = listOf(
            SiteConfig(
                "a", "Home", baseUrl = "admin:PW1@frigate.home", externalUrl = "https://admin:P@W2@f.example.com/x?token=PW3#PW4", rtspBaseUrl = "rtsp://u:PW5@frigate.home",
                username = "admin", password = "PW6", customHeaders = listOf(CustomHeader("X", "PW7")), proxyBasicPass = "PW8", clientCertPath = "/data/PW9", clientCertPassword = "PW10",
                haUrl = "http://u:PW11@ha.local", haExternalUrl = "https://ha.example.com?api_password=PW12", haToken = "PW13", haCustomHeaders = listOf(CustomHeader("X", "PW14")),
                cameraPasswords = mapOf("CAM" to "PW15"), trustedCerts = mapOf("x:1" to "AA"), allowHttp = true,
            ),
        ),
        activeSiteId = "a",
        allowedPlates = listOf(AllowedPlate("KNOWN1", "KNOWN2")),
        allowedCars = listOf(AllowedCar("c", "KNOWN3", "a", imagePath = "/data/KNOWN4", plate = "KNOWN5", subLabel = "KNOWN6")),
        pendingAlerts = listOf(PendingAlert("p", "a", camera = "x", kindLabel = "KNOWN7", isPerson = true, timestampSec = 1)),
    )

    @Test fun anExportLeavesOutLoginsAndPeopleUnlessAsked() {
        val shared = json.encodeToString(portableSettings(loaded, includeSecrets = false, includeKnown = false))
        assertEquals(emptyList<String>(), Regex("PW\\d+|P@W|KNOWN\\d").findAll(shared).map { it.value }.toList())
        assertTrue("frigate.home" in shared && "f.example.com/x" in shared)

        val known = json.encodeToString(portableSettings(loaded, includeSecrets = false, includeKnown = true))
        assertFalse("PW" in known)
        assertEquals(setOf("KNOWN1", "KNOWN2", "KNOWN3", "KNOWN5", "KNOWN6"), Regex("KNOWN\\d").findAll(known).map { it.value }.toSet())

        val all = portableSettings(loaded, includeSecrets = true, includeKnown = false).sites.single()
        assertEquals("PW13", all.haToken)
        assertTrue(all.trustedCerts.isEmpty() && !all.allowHttp && all.clientCertPath.isEmpty() && all.clientCertPassword.isEmpty())
    }

    // ---- taking over someone's config

    private fun refusal(raw: String) = (runCatching { mergeImport(loaded, raw) }.exceptionOrNull() as? BadConfig)?.message

    @Test fun badConfigsAreRefusedInPlainWords() {
        for (raw in listOf("", "hello", "[]", "null", "{}", """{"sites":5}""", """{"sites":[{"id":"a"}]}""", """{"sites":null}""", """{"sites":[]}""")) assertNotNull(raw, refusal(raw))
        assertTrue(refusal("""{"sites":[{"id":"a","name":"Shed","baseUrl":"http://x:99999"}]}""")!!.startsWith("Shed: "))
        // The parser quotes what it chokes on.
        assertFalse("hunter2" in refusal("""{"sites":[{"id":"a","name":"n","password":"hunter2","baseUrl":{}}]}""")!!)
    }

    @Test fun wildNumbersAndDoublesAreMadeSafe() {
        val s = mergeImport(
            loaded,
            """{"settingsVersion":2,"gridColumns":-4,"activeSiteId":"gone","sites":[{"id":"n","name":"1","baseUrl":"frigate.home"},{"id":"n","name":"2"},{"id":"","name":"3"}],
                "favoriteCameras":["n:x","n:x"],"notifPrefs":{"nightStartHour":99,"nightEndHour":-1}}""",
        )
        assertEquals(listOf("n"), s.sites.map { it.id })
        assertEquals("n" to 1, s.activeSiteId to s.gridColumns)
        assertEquals(23 to 0, s.notifPrefs.nightStartHour to s.notifPrefs.nightEndHour)
        assertEquals(listOf("n:x"), s.favoriteCameras)
        assertEquals(1, AppSettings(sites = emptyList(), gridColumns = 99).sane().sites.size)
    }

    @Test fun anImportCannotLowerTheGuard() {
        val s = mergeImport(
            loaded,
            """{"settingsVersion":2,"sites":[{"id":"b","name":"B","baseUrl":"https://f.example.com","allowHttp":true,"trustedCerts":{"f.example.com:443":"AA"},"clientCertPath":"/data/other"}],
                "allowedCars":[{"id":"z","label":"Z","siteId":"b","imagePath":"/data/other"}]}""",
        )
        val b = s.sites.single()
        assertTrue(!b.allowHttp && b.trustedCerts.isEmpty() && b.clientCertPath.isEmpty())
        assertEquals("", s.allowedCars.single { it.id == "z" }.imagePath)
        // Nothing of the server that is gone may turn up at the new one.
        assertTrue(s.pendingAlerts.isEmpty() && s.allowedCars.none { it.siteId == "a" })
    }

    @Test fun anotherServerUnderTheSameIdInheritsNothing() {
        val s = mergeImport(loaded, """{"settingsVersion":2,"sites":[{"id":"a","name":"Work","baseUrl":"https://work.example.com"}]}""")
        assertTrue(s.pendingAlerts.isEmpty() && s.allowedCars.isEmpty())
        // The same server under another address book entry keeps its own.
        val same = mergeImport(loaded, json.encodeToString(portableSettings(loaded, includeSecrets = true, includeKnown = false)))
        assertEquals(loaded.pendingAlerts, same.pendingAlerts)
        assertEquals(1, same.allowedCars.size)
    }

    @Test fun anExportComesBackWithTheLoginsThatWereHere() {
        val shared = json.encodeToString(portableSettings(loaded, includeSecrets = false, includeKnown = false))
        assertEquals(loaded.sites, mergeImport(loaded, shared).sites)
        assertEquals("", mergeImport(AppSettings(), shared).sites.single().password)
    }

    @Test fun hugeFilesAreNotReadToTheEnd() {
        assertEquals(10, ByteArray(10).inputStream().readAtMost(10).size)
        assertTrue(runCatching { ByteArray(11).inputStream().readAtMost(10) }.exceptionOrNull() is IOException)
    }

    // ---- changing and removing servers

    @Test fun removingAServerTakesEverythingOfItsAlong() {
        val two = AppSettings(
            sites = listOf(SiteConfig("a", "A"), SiteConfig("b", "B")), activeSiteId = "a",
            notifPrefs = NotificationPrefs(mutedCameras = setOf("a:x", "b:x"), snoozedCameras = mapOf("a:x" to 1L, "b:x" to 1L)),
            allowedPlates = listOf(AllowedPlate("1", siteId = "a"), AllowedPlate("2", siteId = "b"), AllowedPlate("3")),
            allowedCars = listOf(AllowedCar("1", "x", "a"), AllowedCar("2", "x", "b")),
            pendingAlerts = listOf("a", "b").map { PendingAlert(it, it, camera = "x", kindLabel = "Car", isPerson = false, timestampSec = 1) },
            favoriteCameras = listOf("a:x", "b:x"), hiddenCameras = setOf("a:x", "b:x"), customCameraOrder = mapOf("a" to listOf("x"), "b" to listOf("x")),
            alertProgress = mapOf("a" to AlertProgress(1.0), "b" to AlertProgress(1.0)),
        )
        val left = two.withoutSite("a")
        assertEquals("b", left.activeSiteId)
        assertFalse(Regex("\"a[\":]").containsMatchIn(json.encodeToString(left)))
        assertEquals(listOf("2", "3"), left.allowedPlates.map { it.plate })
        assertEquals(left, left.withoutSite("b"))
        assertNull(left.copy(pendingAlerts = two.pendingAlerts.take(1)).alertToReplay())
    }

    @Test fun alertsStartFromNowWhenWhatTheyWatchChanges() {
        val site = SiteConfig("a", "A", baseUrl = "http://x")
        val s = AppSettings(sites = listOf(site), notifPrefs = NotificationPrefs(enabled = true), alertProgress = mapOf("a" to AlertProgress(5.0)))
        fun startsAgain(now: AppSettings) = now.alertProgress["a"].let { it?.startedAt != null && it.recent.isEmpty() }
        assertEquals(s.alertProgress, s.withSite(site.copy(name = "B")).alertProgress)
        assertTrue(startsAgain(s.withSite(site.copy(baseUrl = "http://y"))))
        assertTrue(startsAgain(s.withSite(site.copy(outdoorCameras = listOf("x")))))
        assertEquals(s.alertProgress, s.withNotifPrefs(s.notifPrefs.copy(vibrate = false)).alertProgress)
        assertTrue(startsAgain(s.withNotifPrefs(s.notifPrefs.copy(outdoorOnly = false))))
        val off = s.withNotifPrefs(s.notifPrefs.copy(enabled = false))
        assertTrue(startsAgain(off.withNotifPrefs(s.notifPrefs)))
    }

    @Test fun wideningTheHoursDoesNotRaiseOldAlerts() {
        val prefs = NotificationPrefs(enabled = true, nightModeOnly = true, nightStartHour = 22, nightEndHour = 6)
        val s = AppSettings(sites = listOf(SiteConfig("a", "A", baseUrl = "http://x")), notifPrefs = prefs, alertProgress = mapOf("a" to AlertProgress(5.0)))
        assertNotNull(s.withNotifPrefs(prefs.copy(nightModeOnly = false)).alertProgress["a"]?.startedAt)
        assertNotNull(s.withNotifPrefs(prefs.copy(nightStartHour = 18)).alertProgress["a"]?.startedAt)
        assertNotNull(s.withSecurityMode(SecurityMode.NIGHT).alertProgress["a"]?.startedAt)
        assertEquals(s.alertProgress, s.withSecurityMode(s.securityMode).alertProgress)
    }

    @Test fun anImportOnlyAlertsAboutWhatComesAfterIt() {
        val before = System.currentTimeMillis() / 1000.0
        val s = mergeImport(loaded, """{"settingsVersion":2,"sites":[{"id":"b","name":"B","baseUrl":"https://f.example.com"}]}""")
        assertTrue(s.alertProgress.getValue("b").startedAt!! >= before)
        assertEquals(setOf("b"), s.alertProgress.keys)
    }

    // ---- texts

    @Test fun thePrivacyTextInTheAppIsThePublishedOne() {
        fun read(path: String) = File(path).readText().replace("\r\n", "\n")
        val inApp = read("src/main/res/raw/privacy.txt")
        assertTrue(inApp.isNotBlank())
        assertTrue(read("../docs/privacy.md").endsWith(inApp))
    }

    /** allowBackup alone doesn't stop every phone from copying app data to a new one. */
    @Test fun nothingIsCopiedToBackupsOrANewPhone() {
        assertTrue("@xml/data_extraction_rules" in File("src/main/AndroidManifest.xml").readText())
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        val places = listOf("root", "file", "database", "sharedpref", "external").flatMap { listOf(it, "device_$it") } - "device_external"
        for (way in listOf("cloud-backup", "device-transfer")) {
            val part = rules.substringAfter("<$way>", "").substringBefore("</$way>")
            places.forEach { assertTrue("$way $it", "<exclude domain=\"$it\" path=\".\" />" in part) }
            assertFalse("<include" in part)
        }
    }

    @Test fun fileNamesStayInsideTheirFolder() {
        assertEquals("FrigView_Home_shed_Gate", safeFileName("FrigView_Home/shed_Gate"))
        assertEquals("etc_passwd", safeFileName("../../etc/passwd"))
        assertEquals("Wh\u0101nau", safeFileName("Wh\u0101nau"))
        assertEquals("FrigView", safeFileName("///"))
        assertEquals(80, safeFileName("x".repeat(500)).length)
    }

    @Test fun theWidgetNeverCallsAnUnknownSirenOff() {
        assertEquals("Siren unknown, lights off \u00b7 14:05", widgetStatus(picture = true, homeAssistant = true, siren = null, lights = false, at = "14:05"))
        assertEquals("Can't reach Frigate \u00b7 14:05", widgetStatus(picture = false, homeAssistant = false, siren = null, lights = null, at = "14:05"))
    }
}
