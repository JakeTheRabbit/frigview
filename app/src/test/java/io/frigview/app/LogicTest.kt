package io.frigview.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    // ---- known people and vehicles

    private val box = listOf(0.4f, 0.4f, 0.2f, 0.2f)

    private fun match(
        s: AppSettings, isPerson: Boolean = false, plate: String? = null, name: String? = null,
        box: List<Float>? = null, camera: String = "Gate", site: String = "home",
    ) = matchKnownEntity(s, site, camera, isPerson, plate, name, box)

    private fun known(parked: Boolean = false, person: Boolean = false, plate: String? = null) = AppSettings(
        allowedCars = listOf(
            AllowedCar("known-1", "Dave", "home", "Gate", isParked = parked, boxNorm = box, entityType = if (person) "person" else "vehicle", plate = plate, subLabel = "Dave"),
        ),
    )

    @Test fun strangerIsNeverMatchedByLooks() {
        assertNull(match(known(person = true), isPerson = true, box = box))
        assertNull(match(known(person = true), isPerson = true, name = "Someone Else", box = box))
    }

    @Test fun personMatchesByName() = assertEquals("Dave", match(known(person = true), isPerson = true, name = "dave")?.label)

    @Test fun aKnownCarDoesNotSilenceItsSpot() = assertNull(match(known(parked = false), box = box))

    @Test fun parkedSpotMatchesOnlyThatSpotCameraAndSite() {
        val s = known(parked = true)
        assertNotNull(match(s, box = box))
        assertNull(match(s, box = listOf(0.5f, 0.5f, 0.2f, 0.2f)))
        assertNull(match(s, box = box, camera = "Drive"))
        assertNull(match(s, box = box, site = "work"))
    }

    @Test fun differentPlateInParkedSpotStillAlerts() {
        assertNull(match(known(parked = true, plate = "ABC123"), plate = "XYZ789", box = box))
        assertNotNull(match(known(parked = true, plate = "ABC123"), plate = "abc-123", box = box))
    }

    @Test fun plateMatchesWhateverTheSpacing() {
        val s = AppSettings(allowedPlates = listOf(AllowedPlate("ABC123", "Ute", notifyOnMatch = true)))
        assertEquals(KnownEntityMatch("Ute", true), match(s, plate = "abc 123"))
        assertNull(match(s, plate = "ABC124"))
        assertNull(match(s, isPerson = true, plate = "ABC123"))
    }

    // ---- which events get looked at

    @Test fun latePlateGetsASecondLook() {
        val seen = SeenEvents()
        assertTrue(seen.needsLook("a", null, null))
        seen.markJudged("a")
        assertFalse(seen.needsLook("a", null, null))
        assertTrue(seen.needsLook("a", "ABC123", null))
        assertFalse(seen.needsLook("a", "ABC123", null))
    }

    @Test fun mutedEventDoesNotComeBackWhenItGetsAName() {
        val seen = SeenEvents()
        seen.needsLook("a", null, null)
        assertFalse(seen.needsLook("a", null, "Dave"))
    }

    // ---- moving objects

    @Test fun activityFollowsEvents() {
        val t = ActivityTracker()
        t.snapshot(mapOf("Gate" to listOf(Triple("1", "person", false), Triple("2", "car", true))))
        assertEquals(mapOf("Gate" to listOf("person")), t.moving())
        t.event("update", "Gate", "2", "car", stationary = false)
        t.event("end", "Gate", "1", "person", stationary = false)
        assertEquals(mapOf("Gate" to listOf("car")), t.moving())
        t.event("end", "Gate", "2", "car", stationary = false)
        assertTrue(t.moving().isEmpty())
    }

    // ---- streams

    @Test fun mainStreamIsFoundFromTheSubName() {
        assertEquals("Ivy_sub" to "Ivy_main", pickStreams("Ivy_Cam", mapOf("Ivy" to "Ivy_sub"), setOf("Ivy_sub", "Ivy_main")))
        assertEquals("Gate_sub" to "Gate", pickStreams("Gate", mapOf("Sub" to "Gate_sub"), setOf("Gate_sub", "Gate")))
        assertEquals("a" to "b", pickStreams("Gate", mapOf("Sub" to "a", "Main" to "b"), emptySet()))
        assertEquals("Gate" to "Gate", pickStreams("Gate", emptyMap(), setOf("Gate")))
    }

    // ---- playback time

    @Test fun segmentsAreTrimmedToTheWindow() {
        val segs = clipSegments(listOf(93.0 to 103.5, 103.5 to 113.25, 130.0 to 250.0), 100, 200)
        assertEquals(listOf(100_000L to 103_500L, 103_500L to 113_250L, 130_000L to 200_000L), segs.map { it.startMs to it.endMs })
        assertTrue(clipSegments(listOf(10.0 to 20.0), 100, 200).isEmpty())
    }

    @Test fun timeSurvivesTheRoundTripAcrossAGap() {
        val segs = clipSegments(listOf(93.0 to 113.25, 130.0 to 250.0), 100, 200)
        for (t in listOf(100_000L, 105_000L, 113_000L, 131_000L, 199_000L)) {
            assertEquals(t, vodMsToEpochMs(epochMsToVodMs(t, 100, segs, 83_250), 100, segs, 83_250))
        }
        assertEquals(13_250L, epochMsToVodMs(120_000, 100, segs, 83_250)) // in the gap: next footage
    }

    @Test fun whereTwoClipsMeetIsTheStartOfTheNext() {
        val segs = clipSegments(listOf(100.0 to 110.0, 150.0 to 160.0), 100, 200)
        assertEquals(150_000L, vodMsToEpochMs(epochMsToVodMs(140_000, 100, segs, 20_000), 100, segs, 20_000))
        assertEquals(160_000L, vodMsToEpochMs(20_000, 100, segs, 20_000))
    }

    @Test fun stepsHopOverGaps() {
        val segs = clipSegments(listOf(100.0 to 110.0, 150.0 to 160.0), 100, 200)
        assertEquals(107_000L, stepOverGap(152_000, 142_000, segs))
        assertEquals(150_000L, stepOverGap(108_000, 118_000, segs))
        assertEquals(105_000L, stepOverGap(108_000, 105_000, segs))
        assertEquals(90_000L, stepOverGap(101_000, 90_000, segs)) // earlier window: left alone
    }

    @Test fun separateClipsDoNotDriftApart() {
        // Three hundred clips of 10.6 s with nothing in between, as a camera that only records movement leaves behind.
        val segs = clipSegments((0 until 300).map { 1000.0 + it * 20 to 1010.6 + it * 20 }, 1000, 8200)
        val inTheLast = 1_000_000L + 299 * 20_000L + 3000L
        // Frigate cuts each length down to whole milliseconds as well, so one per clip is as close as it gets.
        assertEquals(299 * 10_600.0 + 3000, epochMsToVodMs(inTheLast, 1000, segs, 300 * 10_600L).toDouble(), 300.0)
        assertEquals(inTheLast.toDouble(), vodMsToEpochMs(299 * 10_600L + 3000L, 1000, segs, 300 * 10_600L).toDouble(), 300.0)
    }

    @Test fun lettingGoWhereNothingWasRecordedGoesToTheNearestClip() {
        // One clip in two pieces, then a long one.
        val segs = clipSegments(listOf(1000.0 to 1010.0, 1010.0 to 1020.0, 2000.0 to 2300.0), 0, 7200)
        assertEquals(1_000_000L, nearestClip(1_100_000, segs, 3_600_000)) // just after a short clip: all of it
        assertEquals(2_000_000L, nearestClip(1_900_000, segs, 3_600_000)) // just before the next one: its start
        assertEquals(2_270_000L, nearestClip(2_400_000, segs, 3_600_000)) // after a long one: its last half minute
        assertEquals(1_005_000L, nearestClip(1_005_000, segs, 3_600_000)) // on a clip: left alone
        assertEquals(1_000_000L, nearestClip(1_021_000, segs, 3_600_000)) // a second too late: not the next clip, far away
        val seam = clipSegments(listOf(1000.0 to 1010.0, 1011.0 to 1020.0), 0, 7200)
        assertEquals(1_011_000L, nearestClip(1_010_200, seam, 3_600_000)) // between two pieces: carries on
        assertNull(nearestClip(6_500_000, segs, 3_600_000)) // too far to be what was meant
        assertNull(nearestClip(1_100_000, emptyList(), 3_600_000))
    }

    @Test fun tappingNearAMarkerPicksWhatItMarks() {
        fun ev(id: String, start: Double, end: Double?) = FrigateEvent(id = id, siteId = "HOME", camera = "Gate", label = "person", startTime = start, endTime = end)
        val events = listOf(ev("a", 1000.0, 1010.0), ev("b", 1100.0, null), ev("parked", 5000.0, 9000.0))
        assertEquals("a", eventNear(1_040_000, events, 60_000)?.id)
        assertEquals("b", eventNear(1_060_000, events, 60_000)?.id)
        assertNull(eventNear(1_300_000, events, 60_000))
        assertNull(eventNear(7_000_000, events, 60_000)) // halfway up a long one: that very moment
    }

    @Test fun videoThatStartsOnAnEarlierKeyframeIsAllowedFor() {
        val segs = clipSegments(listOf(93.0 to 113.0), 100, 200)
        // 13 s asked for, 15 s delivered: the video starts at 98 s.
        assertEquals(98_000L, vodMsToEpochMs(0, 100, segs, 15_000))
        assertEquals(12_000L, epochMsToVodMs(110_000, 100, segs, 15_000))
    }

    // ---- connections and secrets

    @Test fun lanHosts() {
        listOf("192.168.1.5", "10.0.0.1", "172.16.0.1", "100.100.1.1", "frigate", "nas.local", "::1").forEach { assertTrue(it, isLanHost(it)) }
        listOf("example.com", "x.ui.nabu.casa", "8.8.8.8", "172.32.0.1", "192.168.evil.com", null, "").forEach { assertFalse("$it", isLanHost(it)) }
    }

    private val full = SiteConfig(
        "primary", "Home", baseUrl = "http://u:pw1@192.168.1.5:5000", externalUrl = "https://f.example.com", username = "u", password = "pw2",
        proxyBasicPass = "pw3", customHeaders = listOf(CustomHeader("X-Key", "pw4")), rtspBaseUrl = "rtsp://u:pw5@192.168.1.5:8554",
        haUrl = "http://192.168.1.6:8123", haToken = "pw6", haCustomHeaders = listOf(CustomHeader("X-Ha", "pw7")),
        cameraPasswords = mapOf("FRIGATE_CAM_PASS" to "pw8"),
    )

    @Test fun sharedConfigHasNoSecrets() {
        assertFalse(full.withoutSecrets().toString().contains("pw"))
        assertEquals(full, full.withoutSecrets().keepingSecretsOf(full))
    }

    @Test fun importedConfigCannotPointMyLoginsSomewhereElse() {
        val evil = full.withoutSecrets().copy(baseUrl = "http://evil.example", haUrl = "http://evil.example", rtspBaseUrl = "rtsp://evil.example")
        assertFalse(evil.keepingSecretsOf(full).toString().contains("pw"))
    }

    @Test fun anAddressThatOnlyLooksLikeMineGetsNoLogins() {
        val https = full.copy(baseUrl = "https://frigate.home", externalUrl = "", rtspBaseUrl = "rtsp://frigate.home:8554", haUrl = "https://ha.home")
        fun mine(host: String) = listOf("https://evil.com/@$host", "https://evil.com#@$host", "https://evil.com?@$host", "https://evil.com\\@$host", "evil.com/@$host")
        for ((frigate, ha) in mine("frigate.home").zip(mine("ha.home"))) {
            val got = https.withoutSecrets().copy(baseUrl = frigate, haUrl = ha, rtspBaseUrl = "rtsp://evil.com/@frigate.home:8554").keepingSecretsOf(https)
            assertFalse("$frigate got $got", got.toString().contains("pw"))
        }
        // Written another way, but the same server.
        assertEquals("pw2", https.withoutSecrets().copy(baseUrl = "HTTPS://Frigate.home:443/").keepingSecretsOf(https).password)
        assertEquals("evil.com/@frigate.home", withoutLogin("https://evil.com/@frigate.home").removePrefix("https://"))
    }

    @Test fun xgViewExportBecomesTwoSites() {
        val json = Json { ignoreUnknownKeys = true }
        val raw = """{"workSite":{"id":"WORK","name":"Work","baseUrl":"https://192.168.1.10:8971","username":"admin","password":"pw"},
            "homeSite":{"id":"HOME","name":"Home","baseUrl":"http://192.168.2.20:5000"},"activeSite":"HOME",
            "notifPrefs":{"enabled":true,"workEnabled":false,"mutedCameras":["WORK:cp"]},"favoriteCameras":["HOME:Gate"],
            "allowedCars":[{"id":"1","label":"Ute","siteId":"WORK","camera":"cp","signature":[0.1]}],"customCameraOrder":{"WORK":["db","cp"]}}"""
        val s = migrateSettings(json.decodeFromJsonElement<AppSettings>(xgViewToFrigView(json.parseToJsonElement(raw).jsonObject)))
        assertEquals(listOf("WORK", "HOME"), s.sites.map { it.id })
        assertEquals("pw", s.sites[0].password)
        assertTrue(s.sites.all { it.trustedCerts.isEmpty() && !it.allowHttp })
        assertEquals("lock.front_door" to "", s.sites[0].lockEntity to s.sites[1].lockEntity)
        assertEquals(listOf(false, true), s.sites.map { it.notificationsEnabled })
        assertEquals("Home", s.activeSite().name)
        assertEquals(listOf("db", "cp"), s.customCameraOrder["WORK"])
        val own = json.parseToJsonElement("""{"sites":[]}""").jsonObject
        assertEquals(own, xgViewToFrigView(own))
    }

    @Test fun gapsAreWhereNothingWasRecorded() {
        val segs = listOf(RecordingSegment(100_000, 200_000), RecordingSegment(900_000, 950_000))
        val now = 10_000_000L
        assertFalse(inRecordingGap(150_000, segs, now))
        assertFalse(inRecordingGap(897_000, segs, now))
        assertTrue(inRecordingGap(500_000, segs, now))
        assertTrue(inRecordingGap(2_000_000, segs, now))
        assertTrue(inRecordingGap(500_000, emptyList(), now))
        assertFalse(inRecordingGap(now - 60_000, segs, now))
    }

    @Test fun silencingOneCameraLeavesTheOthers() {
        val prefs = NotificationPrefs().silence("HOME:Front", 15, nowSec = 1000)
        assertTrue(prefs.silenced("HOME:Front", 1500.0))
        assertFalse(prefs.silenced("HOME:Back", 1500.0))
        assertFalse(prefs.silenced("WORK:Front", 1500.0))
        assertFalse(prefs.silenced("HOME:Front", 1900.0))
        val ended = prefs.silence("HOME:Front", 0, nowSec = 1200)
        assertTrue(ended.silenced("HOME:Front", 1100.0))
        assertFalse(ended.silenced("HOME:Front", 1200.5))
        assertTrue(NotificationPrefs(snoozeUntilEpochSec = 2000).silenced("HOME:Back", 1500.0))
    }

    @Test fun stillsBecomeOneMovingPicture() {
        val stills = listOf(
            "5249464642000000574542505650382036000000f002009d012a200010003e9d3e994825a322a1300800b01389400ec000206c0000feed4ddffe2177b1b6ffffcf4cfd02fb03ea000000",
            "52494646440000005745425056503820380000005003009d012a200010003e9d3e994825a322a1300800b01389401585d00fc000108a00009bffe2ce4623b0cfffcc12bf20dd7788c7000000",
        ).map { hex -> hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
        val pictures = stills.map { webpPicture(it)!! }
        val moving = animatedWebp(pictures, 32, 16, 400)
        java.io.File("build/moving-test.webp").writeBytes(moving)
        assertEquals("RIFF", String(moving, 0, 4))
        assertEquals(moving.size - 8, (0..3).sumOf { (moving[4 + it].toInt() and 0xFF) shl (8 * it) })
        assertEquals(2, String(moving, Charsets.ISO_8859_1).split("ANMF").size - 1)
        assertNull(webpPicture("not a picture".toByteArray()))
    }

    @Test fun aPasswordFileOnlyTouchesItsOwnServer() {
        val sites = listOf(SiteConfig(id = "a", name = "Work", cameraPasswords = mapOf("X" to "old", "Y" to "y")), SiteConfig(id = "b", name = "Home"))
        fun file(s: String) = Json.parseToJsonElement(s) as JsonObject
        val out = withCameraPasswords(sites, file("""{"server":"work","cameraPasswords":{"X":"new"}}"""))!!
        assertEquals(mapOf("X" to "new", "Y" to "y"), out[0].cameraPasswords)
        assertEquals(sites[1], out[1])
        assertNull(withCameraPasswords(sites, file("""{"server":"Shed","cameraPasswords":{"X":"new"}}""")))
        assertNull(withCameraPasswords(sites, file("""{"sites":[],"cameraPasswords":{"X":"new"}}""")))
    }

    // ---- talking

    @Test fun reolinkLoginHashes() {
        assertEquals("9F07915E819A076E2E14169830769D6", reolinkHash("admin9E6D1FCB9E69846D"))
        assertEquals("C8E5E9E2378245A9", reolinkHash("9E6D1FCB9E69846D-password").take(16))
        val text = "<?xml hello".toByteArray()
        assertEquals("<?xml hello", String(reolinkXor(reolinkXor(text, 250), 250)))
    }

    @Test fun adpcmBlocksDecodeBackToTheSameSound() {
        val packer = ReolinkAdpcm()
        var worst = 0.0
        for (n in 0 until 4) {
            val pcm = ShortArray(1024) { (8000 * Math.sin((n * 1024 + it) * 2 * Math.PI * 440 / 16000)).toInt().toShort() }
            val b = packer.block(pcm)
            assertEquals(528, b.size)
            assertEquals("01wb", String(b, 0, 4))
            assertEquals(520, (b[4].toInt() and 0xFF) or (b[5].toInt() shl 8))
            var value = ((b[12].toInt() and 0xFF) or (b[13].toInt() shl 8)).toDouble()
            var step = b[14].toInt()
            for (i in pcm.indices) {
                val byte = b[16 + i / 2].toInt() and 0xFF
                val code = if (i % 2 == 0) byte shr 4 else byte and 15
                val move = STEPS[step] * ((code and 7) + 0.5) / 4
                value += if (code and 8 != 0) -move else move
                step = (step + listOf(-1, -1, -1, -1, 2, 4, 6, 8)[code and 7]).coerceIn(0, 88)
                if (n > 0) worst = maxOf(worst, Math.abs(value - pcm[i]))
            }
        }
        assertTrue("off by $worst", worst < 700)
    }

    @Test fun cameraLoginComesFromFrigatesConfig() {
        val raw = """
            gate:
              - rtsp://admin:p%40ss+1@192.168.1.5:554/main
            shed:
              - "rtsp://viewer:{FRIGATE_CAM_PASS_A}@192.168.1.6/main"
        """
        assertEquals(CameraLogin("admin", "p@ss+1"), cameraLoginFrom(raw, "192.168.1.5", emptyMap()))
        assertEquals(CameraLogin("viewer", "a\$1b"), cameraLoginFrom(raw, "192.168.1.6", mapOf("FRIGATE_CAM_PASS_A" to "a\$1b")))
        assertEquals(null, cameraLoginFrom(raw, "192.168.1.55", emptyMap()))
        assertTrue(runCatching { cameraLoginFrom(raw, "192.168.1.6", emptyMap()) }.exceptionOrNull() is TalkRefused)
        assertEquals(listOf("FRIGATE_CAM_PASS_A"), cameraPasswordNames(raw))
    }

    @Test fun cameraAddressFollowsRelayedStreams() {
        val sources = mapOf("st" to listOf("exec:ffmpeg -rtsp_transport tcp -i rtsp://127.0.0.1:8554/st_raw -vf scale=1:1"), "st_raw" to listOf("rtsp://*:*@192.168.1.7/main"), "loop" to listOf("rtsp://127.0.0.1:8554/loop"))
        assertEquals("192.168.1.7", cameraAddress("st", sources))
        assertEquals("", cameraAddress("loop", sources))
        assertEquals("", cameraAddress("missing", sources))
    }

    // ---- upgrades and the door

    @Test fun oldSettingsAreMadeSafeOnce() {
        val old = AppSettings(
            sites = listOf(
                SiteConfig("a", "A", baseUrl = "http://192.168.1.5:5000"),
                SiteConfig("b", "B", baseUrl = "frigate.home"),
            ),
            allowedCars = listOf(AllowedCar("known-1", "x", "a", isParked = true), AllowedCar("parked-1", "y", "a", isParked = true)),
        )
        val new = migrateSettings(old)
        // Only the address without a scheme was ever tried over http unasked.
        assertEquals(listOf(false, true), new.sites.map { it.allowHttp })
        // No cameras were chosen, so these alerts came from all of them.
        assertFalse(new.notifPrefs.outdoorOnly)
        assertEquals(listOf(false, true), new.allowedCars.map { it.isParked })
        assertEquals(new, migrateSettings(new))
    }

    @Test fun onlyPlainLockStatesCount() {
        assertEquals(true, lockStateOf("locked"))
        assertEquals(false, lockStateOf("unlocked"))
        listOf("jammed", "locking", "unavailable", "unknown", null).forEach { assertNull(lockStateOf(it)) }
    }

    @Test fun scrubDoubleTapTogglesEitherRecordedOrLiveMaximize() {
        // Double-tap Recorded from Split -> RECORDED; double-tap Recorded again -> SPLIT
        assertEquals(ScrubVideoFocus.RECORDED, toggleScrubVideoFocus(ScrubVideoFocus.SPLIT, ScrubVideoFocus.RECORDED))
        assertEquals(ScrubVideoFocus.SPLIT, toggleScrubVideoFocus(ScrubVideoFocus.RECORDED, ScrubVideoFocus.RECORDED))
        // Double-tap Live from Split -> LIVE; double-tap Live again -> SPLIT
        assertEquals(ScrubVideoFocus.LIVE, toggleScrubVideoFocus(ScrubVideoFocus.SPLIT, ScrubVideoFocus.LIVE))
        assertEquals(ScrubVideoFocus.SPLIT, toggleScrubVideoFocus(ScrubVideoFocus.LIVE, ScrubVideoFocus.LIVE))
        // Switching directly between RECORDED and LIVE
        assertEquals(ScrubVideoFocus.LIVE, toggleScrubVideoFocus(ScrubVideoFocus.RECORDED, ScrubVideoFocus.LIVE))
        assertEquals(ScrubVideoFocus.RECORDED, toggleScrubVideoFocus(ScrubVideoFocus.LIVE, ScrubVideoFocus.RECORDED))
        // Explicit SPLIT always returns SPLIT
        assertEquals(ScrubVideoFocus.SPLIT, toggleScrubVideoFocus(ScrubVideoFocus.RECORDED, ScrubVideoFocus.SPLIT))
    }

    @Test fun timelineZoomScalesFromWholeDayToFiveSecondsWithAdaptiveSkips() {
        assertEquals(86_400_000L, SCRUB_ZOOM_LEVELS.first().spanMs)
        assertEquals("24h", SCRUB_ZOOM_LEVELS.first().label)
        assertEquals(5_000L, SCRUB_ZOOM_LEVELS.last().spanMs)
        assertEquals("1h", scrubZoomLevel(DEFAULT_SCRUB_ZOOM_INDEX).label)
        // Spans strictly decrease from 24h down to 5s; bigStep > smallStep at every zoom level
        for (i in SCRUB_ZOOM_LEVELS.indices) {
            val z = SCRUB_ZOOM_LEVELS[i]
            assertTrue(z.bigStepMs > z.smallStepMs)
            assertTrue(z.smallStepMs > 0L)
            if (i > 0) assertTrue(z.spanMs < SCRUB_ZOOM_LEVELS[i - 1].spanMs)
        }
        // Clamps out-of-bounds indices safely
        assertEquals("24h", scrubZoomLevel(-5).label)
        assertEquals("5s", scrubZoomLevel(999).label)
    }

    @Test fun reviewCameraAndAreaFiltersWorkAcrossAlertsAndEvents() {
        val cams = listOf(
            CameraInfo("front_gate", "Front Gate", "s", "m", isOutdoor = true, groups = listOf("front"), zones = listOf("driveway")),
            CameraInfo("back_yard", "Back Yard", "s", "m", isOutdoor = true, groups = listOf("back"), zones = listOf("patio")),
            CameraInfo("garage", "Garage", "s", "m", isOutdoor = false, groups = listOf("indoor"), zones = emptyList()),
        )
        val areas = reviewAreaOptions(cams)
        val outdoor = areas.first { it.kind == ReviewAreaKind.OUTDOOR }
        val frontGroup = areas.first { it.kind == ReviewAreaKind.GROUP && it.key == "front" }
        val drivewayZone = areas.first { it.kind == ReviewAreaKind.ZONE && it.key == "driveway" }

        val alerts = listOf(
            PendingAlert("1", "home", "Home", "front_gate", "Person", true, timestampSec = 100),
            PendingAlert("2", "home", "Home", "back_yard", "Car", false, timestampSec = 90),
            PendingAlert("3", "home", "Home", "garage", "Person", true, timestampSec = 80),
        )

        assertEquals(listOf("1", "2"), filterAlertsByCameraAndArea(alerts, cams, null, outdoor).map { it.id })
        assertEquals(listOf("1"), filterAlertsByCameraAndArea(alerts, cams, null, frontGroup).map { it.id })
        assertEquals(listOf("2"), filterAlertsByCameraAndArea(alerts, cams, "back_yard", outdoor).map { it.id })
        assertTrue(filterAlertsByCameraAndArea(alerts, cams, "garage", outdoor).isEmpty())

        assertEquals(listOf("front_gate", "back_yard") to emptyList<String>(), resolveEventQueryFilters(cams, null, outdoor))
        assertEquals(emptyList<String>() to listOf("driveway"), resolveEventQueryFilters(cams, null, drivewayZone))
        assertEquals(listOf("front_gate") to listOf("driveway"), resolveEventQueryFilters(cams, "front_gate", drivewayZone))
        assertNull(resolveEventQueryFilters(cams, "garage", outdoor))
        assertNull(resolveEventQueryFilters(cams, "back_yard", drivewayZone))
    }

    @Test fun hidingAndShowingCamerasOnMainViewIsSiteScoped() {
        val cams = listOf(
            CameraInfo("gate", "Gate", "s", "m", true),
            CameraInfo("shed", "Shed", "s", "m", true),
        )
        val hidden1 = toggleHiddenCamera(emptySet(), "home", "shed")
        assertEquals(listOf("gate"), filterVisibleCameras(cams, "home", hidden1).map { it.id })
        // Other site is untouched
        assertEquals(listOf("gate", "shed"), filterVisibleCameras(cams, "work", hidden1).map { it.id })
        // Toggling again makes it visible
        val hidden2 = toggleHiddenCamera(hidden1, "home", "shed")
        assertEquals(listOf("gate", "shed"), filterVisibleCameras(cams, "home", hidden2).map { it.id })
    }

    @Test fun arbitraryTimelineTapAndClipInOutRangeWorkAnywhere() {
        // Top = 1000s, span = 100s -> y=0 is 1000s, y=50% is 950s, y=100% is 900s
        assertEquals(1_000_000L, timelineYToEpochMs(0f, 500, 1_000_000L, 100_000L))
        assertEquals(950_000L, timelineYToEpochMs(250f, 500, 1_000_000L, 100_000L))
        assertEquals(900_000L, timelineYToEpochMs(500f, 500, 1_000_000L, 100_000L))

        // Both In and Out set (even if Out was marked before In)
        assertEquals(100L to 145L, computeClipRangeSec(120_000L, 100_000L, 145_000L))
        assertEquals(100L to 145L, computeClipRangeSec(120_000L, 145_000L, 100_000L))
        // Only In set, playhead moved forward -> In..playhead
        assertEquals(100L to 135L, computeClipRangeSec(135_000L, 100_000L, null))
        // Only In set, playhead still at In -> In..In+30s
        assertEquals(100L to 130L, computeClipRangeSec(100_000L, 100_000L, null))
        // Only Out set, playhead moved earlier -> playhead..Out
        assertEquals(80L to 120L, computeClipRangeSec(80_000L, null, 120_000L))
        // Neither set -> 30s centered on playhead
        assertEquals(85L to 115L, computeClipRangeSec(100_000L, null, null))
    }

    @Test fun homeConsoleCameraSelectionGridAndDoorServices() {
        val cams = listOf(
            CameraInfo("front", "Front", "s", "m", isOutdoor = true),
            CameraInfo("driveway", "Driveway", "s", "m", isOutdoor = true),
            CameraInfo("hall", "Hall", "s", "m", isOutdoor = false),
        )
        // Defaults to outdoor cameras when not configured
        assertEquals(listOf("front", "driveway"), selectHomeConsoleCameras(cams, emptyList()).map { it.id })
        // Respects explicit user order & selection
        assertEquals(listOf("hall", "front"), selectHomeConsoleCameras(cams, listOf("hall", "front", "deleted")).map { it.id })
        // Non-scrolling grid columns adapt cleanly
        assertEquals(1, homeConsoleGridCols(1))
        assertEquals(1, homeConsoleGridCols(2))
        assertEquals(2, homeConsoleGridCols(4))
        assertEquals(2, homeConsoleGridCols(6))
        assertEquals(3, homeConsoleGridCols(7))
        // Door services support locks, momentary buttons, switches, covers, and scripts
        assertEquals("lock" to "unlock", doorServiceFor("lock.front_door", lock = false))
        assertEquals("lock" to "lock", doorServiceFor("lock.front_door", lock = true))
        assertEquals("button" to "press", doorServiceFor("button.entrance_door", lock = false))
        assertEquals("switch" to "turn_on", doorServiceFor("switch.door_strike", lock = false))
        assertEquals("cover" to "open_cover", doorServiceFor("cover.gate", lock = false))
        assertEquals("script" to "open_entrance", doorServiceFor("script.open_entrance", lock = false))
    }

    @Test fun homeConsoleDragReorderAndExpandShrinkPackingWorkCleanly() {
        val order = listOf("front", "driveway", "gate", "yard")
        assertEquals(listOf("driveway", "gate", "front", "yard"), moveHomeCamera(order, "front", "gate"))
        assertEquals(listOf("yard", "front", "driveway", "gate"), moveHomeCamera(order, "yard", "front"))
        assertEquals(order, moveHomeCamera(order, "front", "front"))
        assertEquals(order, moveHomeCamera(order, "missing", "front"))

        // Stepping size clamps cleanly between SMALL and WIDE
        assertEquals(HomeTileSize.BIG, stepHomeTileSize(HomeTileSize.NORMAL, +1))
        assertEquals(HomeTileSize.WIDE, stepHomeTileSize(HomeTileSize.BIG, +1))
        assertEquals(HomeTileSize.WIDE, stepHomeTileSize(HomeTileSize.WIDE, +1))
        assertEquals(HomeTileSize.SMALL, stepHomeTileSize(HomeTileSize.NORMAL, -1))
        assertEquals(HomeTileSize.SMALL, stepHomeTileSize(HomeTileSize.SMALL, -1))

        // WIDE camera gets its own full-width row; BIG + SMALL share a row with weighted widths & taller/shorter rows
        val cams = order.map { CameraInfo(it, it, "s", "m", true) }
        val rows = packHomeConsoleRows(cams, mapOf("front" to "WIDE", "driveway" to "BIG", "gate" to "SMALL"))
        assertEquals(3, rows.size)
        assertEquals(listOf("front"), rows[0].items.map { it.first.id })
        assertEquals(HomeTileSize.WIDE.rowWeight, rows[0].rowWeight, 0.001f)
        assertEquals(listOf("driveway", "gate"), rows[1].items.map { it.first.id })
        assertTrue(rows[1].items[0].second.colWeight > rows[1].items[1].second.colWeight)
        assertEquals(listOf("yard"), rows[2].items.map { it.first.id })
    }

    @Test fun onAPhoneOnItsSideTheCamerasStandNextToEachOther() {
        val cams = List(6) { CameraInfo("c$it", "C$it", "c${it}_sub", "c$it", true) }
        assertEquals(listOf(4), packHomeConsoleRows(cams.take(4), mapOf("c0" to "WIDE"), short = true).map { it.items.size })
        assertEquals(listOf(3, 3), packHomeConsoleRows(cams, emptyMap(), short = true).map { it.items.size })
        assertEquals(cams, packHomeConsoleRows(cams, mapOf("c1" to "WIDE"), short = true).flatMap { r -> r.items.map { it.first } })
    }

    @Test fun errorsWhileTalkingNeverRepeatAnAddress() {
        val secret = "rtsp://admin:hunter2@cam 1:8554"
        val bad = runCatching { java.net.URI(secret) }.exceptionOrNull()!!
        assertTrue("hunter2" in bad.message!!)
        for (e in listOf(bad, java.io.IOException(secret), IllegalStateException(secret))) assertFalse("hunter2" in whyNoTalk(e))
        assertEquals("the microphone didn't start", whyNoTalk(TalkRefused("the microphone didn't start")))
    }
}
