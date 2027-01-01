package io.frigview.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertLogicTest {
    private fun event(id: Int, at: Double) = FrigateEvent("e$id", "home", "Gate", "person", startTime = at)

    /** Answers the way Frigate does: newest first, up to the limit, strictly between the two times. */
    private fun frigate(events: List<FrigateEvent>): suspend (Long, Long?, Int) -> List<FrigateEvent>? = { after, before, limit ->
        events.filter { it.startTime > after && (before == null || it.startTime < before) }.sortedByDescending { it.startTime }.take(limit)
    }

    // ---- catching up

    @Test fun nothingIsMissedAfterALongBreak(): Unit = runBlocking {
        val all = List(730) { event(it, 100_000.0 + it * 7.3) }
        val found = eventsSince(AlertProgress(100_000.0), nowSec = 106_000.0, fetchPage = frigate(all))!!
        assertEquals(all.map { it.id }.drop(1), found.map { it.id }.filter { it != "e0" })
        assertEquals(found.sortedBy { it.startTime }, found)
    }

    @Test fun manyInOneSecondDoNotLoopForever(): Unit = runBlocking {
        var asked = 0
        val all = List(150) { event(it, 100_000.5) }
        val found = eventsSince(AlertProgress(100_000.0), 100_010.0) { a, b, l -> asked++; frigate(all)(a, b, l) }!!
        assertEquals(100, found.size)
        assertTrue(asked <= 3)
    }

    @Test fun aBreakHalfwayCountsAsNotLookedAt(): Unit = runBlocking {
        var asked = 0
        val all = List(250) { event(it, 100_000.0 + it) }
        assertNull(eventsSince(AlertProgress(100_000.0), 100_300.0) { a, b, l -> if (++asked == 2) null else frigate(all)(a, b, l) })
    }

    @Test fun veryOldEventsAreLeftAlone(): Unit = runBlocking {
        var from = 0L
        eventsSince(AlertProgress(1_000.0), nowSec = 1_000_000.0) { a, _, _ -> from = a; emptyList() }
        assertEquals((1_000_000.0 - MAX_CATCH_UP_SEC).toLong(), from)
    }

    @Test fun progressFollowsFrigatesClockAndNeverGoesBack() {
        val one = AlertProgress(0.0).after(listOf(event(1, 5_000.0), event(2, 5_100.0)))
        assertEquals(AlertProgress(5_100.0, listOf("e1", "e2")), one)
        assertEquals(5_100.0, one.after(emptyList()).until, 0.0)
        // Late arrivals within the look-back are remembered, ones from long before aren't.
        assertEquals(listOf("e4"), one.after(listOf(event(3, 4_000.0), event(4, 5_050.0))).recent)
    }

    // ---- whether and how to alert

    @Test fun nightOnlyGoesByWhenItHappened() {
        val s = AppSettings(notifPrefs = NotificationPrefs(nightModeOnly = true, nightStartHour = 22, nightEndHour = 6))
        assertEquals(listOf(true, true, false, false), listOf(23, 5, 6, 12).map { s.alertsWantedAt(100.0, it) })
        val daytime = s.copy(notifPrefs = s.notifPrefs.copy(nightStartHour = 9, nightEndHour = 17))
        assertEquals(listOf(true, false), listOf(9, 17).map { daytime.alertsWantedAt(100.0, it) })
        val snoozed = AppSettings(notifPrefs = NotificationPrefs(snoozeUntilEpochSec = 200))
        assertFalse(snoozed.alertsWantedAt(199.0, 12))
        assertTrue(snoozed.alertsWantedAt(200.0, 12))
    }

    @Test fun theEndOfTheNightIsStillLookedAtInTheMorning() {
        val s = AppSettings(notifPrefs = NotificationPrefs(nightModeOnly = true, nightStartHour = 22, nightEndHour = 6))
        val hourAt = { at: Double -> (at / 3600).toInt() % 24 }
        val at = { h: Double -> (240 + h) * 3600 }
        assertFalse(s.alertsWantedAt(at(6.1), hourAt(at(6.1))))
        assertTrue("last look at 05:50, now 06:06", s.alertsWantedSince(at(5.9), at(6.1), hourAt))
        assertTrue("never looked", s.alertsWantedSince(0.0, at(7.0), hourAt))
        assertFalse("looked after the night ended", s.alertsWantedSince(at(6.5), at(12.0), hourAt))
        assertFalse("longer ago than is caught up on", s.alertsWantedSince(at(5.9), at(14.0), hourAt))
    }

    @Test fun afterARestartOnlyNewFactsAboutAnEventCount() {
        val seen = SeenEvents()
        seen.remember("a:1", "ABC123", judged = true)
        seen.remember("a:2", null, judged = false)
        assertFalse(seen.needsLook("a:1", "ABC123", null))
        assertFalse(seen.needsLook("a:2", null, null))
        assertTrue(seen.isJudged("a:1"))
        assertTrue("its plate was corrected", seen.needsLook("a:1", "XYZ789", null))
        assertFalse("dismissed or muted before the restart", seen.needsLook("a:2", "XYZ789", null))
        assertTrue("one never seen", seen.needsLook("a:3", null, null))
    }

    @Test fun picturesGoWithTheirAlerts() {
        val minute = 60_000L
        val s = AppSettings(
            sites = listOf(SiteConfig("home", "Home")),
            pendingAlerts = listOf(PendingAlert("home-1_a", "home", camera = "x", kindLabel = "Car", isPerson = false, timestampSec = 1)),
        )
        val files = mapOf(
            "home-1_a.jpg" to 60 * minute, "clip-home-1_a" to 60 * minute, // still listed
            "home-2_b.jpg" to 60 * minute, "clip-home-2_b" to 60 * minute, // dismissed
            "home-3_c.jpg" to minute, // its alert is about to be saved
            "work-1_d.jpg" to minute, "clip-work-1_d" to minute, "homestead-1_e.jpg" to minute, // servers that are gone
        )
        assertEquals(setOf("home-2_b.jpg", "clip-home-2_b", "work-1_d.jpg", "clip-work-1_d", "homestead-1_e.jpg"), leftoverPictures(files, s))
        assertEquals(setOf("home-1_a.jpg"), leftoverPictures(mapOf("home-1_a.jpg" to 8 * 24 * 60 * minute), s))
    }

    @Test fun anAlertIsOnlyReplayedForItsOwnServer() {
        fun alert(id: String, site: String, at: Long) = PendingAlert(id, site, camera = "x", kindLabel = "Car", isPerson = false, timestampSec = at)
        val s = AppSettings(sites = listOf(SiteConfig("home", "Home")), activeSiteId = "home", pendingAlerts = listOf(alert("old", "home", 1), alert("gone", "work", 9)))
        assertEquals("home" to "old", s.alertToReplay()?.let { (site, a) -> site.id to a.id })
        assertNull(s.copy(pendingAlerts = listOf(alert("gone", "work", 9))).alertToReplay())
    }

    @Test fun everySoundAndVibrationChoiceHasItsOwnChannel() {
        val channels = listOf(true, false).flatMap { s -> listOf(true, false).map { v -> alertChannel(s, v) } }
        assertEquals(4, channels.toSet().size)
    }

    @Test fun knownAtOneServerIsAStrangerAtAnother() {
        val s = AppSettings(
            allowedPlates = listOf(AllowedPlate("ABC123", "Ute", siteId = "home"), AllowedPlate("VAN1", "Van")),
            allowedCars = listOf(AllowedCar("p", "Dave", "home", entityType = "person", subLabel = "Dave")),
        )
        fun match(site: String, plate: String? = null, name: String? = null) = matchKnownEntity(s, site, "Gate", isPerson = plate == null, plate, name, null)
        assertNotNull(match("home", plate = "ABC123"))
        assertNull(match("work", plate = "ABC123"))
        assertNotNull(match("work", plate = "VAN1"))
        assertNotNull(match("home", name = "Dave"))
        assertNull(match("work", name = "Dave"))
        // Part of a plate is somebody else's car.
        assertNull(match("home", plate = "ABC12"))
        assertNull(match("home", plate = "XABC1234"))
    }

    // ---- reconnecting

    @Test fun aConnectionThatDropsAtOnceIsTriedLessAndLess() {
        var now = 0L
        val retry = Retry(10_000, 60_000) { now }
        val waits = List(4) { retry.worked(); now += 100; retry.failed() }
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 60_000L), waits)
        assertFalse(retry.due())
        now += 60_000
        assertTrue(retry.due())
        retry.worked()
        now += 60_000
        assertEquals(10_000L, retry.failed())
    }

    // ---- doors and playback

    @Test fun doorsOfferWhatTheyCanDo() {
        assertEquals("Unlock" to "Lock", doorWords("lock.front"))
        assertEquals("Open" to "Close", doorWords("cover.garage"))
        assertEquals("Open" to null, doorWords("script.gate"))
        assertEquals("cover" to "close_cover", doorServiceFor("cover.garage", lock = true))
        assertEquals(true, lockStateOf("closed"))
        assertEquals(false, lockStateOf("open"))
        assertNull(lockStateOf("opening"))
    }

    @Test fun camerasSideBySideMayDriftALittle() {
        assertFalse(outOfStep(10_000, 11_500, speed = 1f))
        assertTrue(outOfStep(10_000, 11_501, speed = 1f))
        assertTrue(outOfStep(10_000, 8_000, speed = 0.25f))
        assertFalse(outOfStep(10_000, 15_000, speed = 4f))
    }
}
