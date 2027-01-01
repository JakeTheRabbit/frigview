package io.frigview.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Backups with a password. Logins in here are made up. */
class BackupTest {
    private val password = "correct horse battery"

    private fun refusal(raw: String, with: String = password): String? =
        (runCatching { Backup.unlock(raw, with) }.exceptionOrNull() as? BadConfig)?.message

    @Test fun aBackupOpensWithItsPasswordOnly() {
        val config = """{"password":"SECRET","name":"Wh\u0101nau"}"""
        val file = Backup.lock(config, password)
        assertTrue(Backup.isOne(file))
        assertEquals(config, Backup.unlock(file, password))
        assertFalse("SECRET" in file || password in file)
        for (wrong in listOf("", "correct horse batter", "Correct horse battery", "$password ")) assertEquals("Wrong password, or the backup is damaged", refusal(file, wrong))
        assertNotEquals("the same twice would show that nothing changed", file, Backup.lock(config, password))
    }

    @Test fun everyChangeToTheFileIsNoticed() {
        val file = Backup.lock("""{"sites":[]}""", password)
        val fields = Regex("\"(salt|iv|data)\":\"([^\"]+)\"").findAll(file).toList()
        assertEquals(3, fields.size)
        for (f in fields) {
            val at = f.groups[2]!!.range.first
            val other = if (file[at] == 'A') 'B' else 'A'
            assertEquals(f.groupValues[1], "Wrong password, or the backup is damaged", refusal(file.replaceRange(at, at + 1, other.toString())))
        }
        assertEquals("Wrong password, or the backup is damaged", refusal(file.dropLast(20)))
        assertEquals("Wrong password, or the backup is damaged", refusal(file.replace("600000", "600001")))
    }

    @Test fun aFileCannotKeepThePhoneBusyOrWeakenTheKey() {
        val file = Backup.lock("{}", password)
        val started = System.nanoTime()
        for (n in listOf("2147483647", "5000001", "99999", "1", "0", "-5")) assertTrue(n, refusal(file.replace("600000", n)) != null)
        assertTrue(System.nanoTime() - started < 1_000_000_000L)
        assertTrue("newer" in refusal(file.replace("\"frigviewBackup\":1", "\"frigviewBackup\":2"))!!)
        for (raw in listOf("""{"frigviewBackup":1}""", """{"frigviewBackup":"x"}""", """{"frigviewBackup":1,"iterations":600000,"salt":"%%","iv":"","data":""}""")) assertTrue(raw, refusal(raw) != null)
    }

    @Test fun otherTextIsNotABackup() {
        for (raw in listOf("", "hello", "[]", "null", "{}", """{"sites":[]}""", """{"sites":[{"name":"frigviewBackup"}]}""")) assertFalse(raw, Backup.isOne(raw))
    }

    /** Written by Node's crypto module, so this holds for the format and not only for this code. */
    @Test fun aBackupFromAnotherProgramOpens() {
        val file = """{"frigviewBackup":1,"iterations":100000,"salt":"AAECAwQFBgcICQoLDA0ODw==","iv":"EBESExQVFhcYGRob","data":"oTRuhxtAa6HubVtAq2nWzIp8ug+IjYbHt3hE+PuJ+2b/cUamYHefKNwUg5OAR591"}"""
        val expected = """{"hello":"from another program"}"""
        assertEquals(expected, Backup.unlock(file, "Wh\u0101nau-cam\u00e9ra 42"))
        // The same letters, the way some keyboards type them.
        assertEquals(expected, Backup.unlock(file, "Wha\u0304nau-came\u0301ra 42"))
    }

    @Test fun aRestoredBackupBringsEverythingItPromises() {
        val site = SiteConfig(
            "a", "Home", baseUrl = "https://frigate.home", username = "admin", password = "PW1", haUrl = "https://ha.local", haToken = "PW2",
            customHeaders = listOf(CustomHeader("X-Key", "PW3")), cameraPasswords = mapOf("FRIGATE_CAM" to "PW4"), homeCameras = listOf("gate"),
            trustedCerts = mapOf("frigate.home:443" to "AA"), allowHttp = true, clientCertPath = "/data/cert.p12", clientCertPassword = "PW5",
        )
        val here = AppSettings(
            settingsVersion = SETTINGS_VERSION, sites = listOf(site), activeSiteId = "a",
            notifPrefs = NotificationPrefs(enabled = true, mutedCameras = setOf("a:gate")),
            allowedPlates = listOf(AllowedPlate("ABC123", "Ute")), allowedCars = listOf(AllowedCar("c", "Dave", "a", imagePath = "/data/c.jpg", entityType = "person")),
        )
        val json = kotlinx.serialization.json.Json { encodeDefaults = false }
        val file = Backup.lock(json.encodeToString(AppSettings.serializer(), portableSettings(here, includeSecrets = true, includeKnown = true)), password)
        val back = mergeImport(AppSettings(), Backup.unlock(file, password))

        assertEquals(site.copy(trustedCerts = emptyMap(), allowHttp = false, clientCertPath = "", clientCertPassword = ""), back.sites.single())
        assertEquals(here.notifPrefs, back.notifPrefs)
        assertEquals(here.allowedPlates, back.allowedPlates)
        assertEquals(here.allowedCars.map { it.copy(imagePath = "") }, back.allowedCars)
    }
}
