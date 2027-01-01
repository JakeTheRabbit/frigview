package io.frigview.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSearchTest {
    private fun event(id: Int, at: Double, plate: String? = null) = FrigateEvent("e$id", "home", "front_gate", "car", plate = plate, startTime = at)

    /** One event a minute, the newest being e0. */
    private fun busy(count: Int, plates: Map<Int, String> = emptyMap()) = List(count) { event(it, 1_000_000.0 - it * 60, plates[it]) }

    /** Answers the way Frigate does: newest first, up to the limit, strictly before the given time. */
    private fun frigate(events: List<FrigateEvent>): suspend (Long?, Int) -> List<FrigateEvent>? = { before, limit ->
        events.filter { before == null || it.startTime < before }.sortedByDescending { it.startTime }.take(limit)
    }

    @Test fun aPlateIsFoundBehindHundredsOfOtherEvents(): Unit = runBlocking {
        val result = searchBack("abc123", fetchPage = frigate(busy(750, mapOf(5 to "ABC123", 700 to "ABC123"))))!!
        assertEquals(listOf("e5", "e700"), result.found.map { it.id })
        assertNull(result.lookedBackTo)
    }

    @Test fun aLongSearchStopsAndSaysHowFarItGot(): Unit = runBlocking {
        val all = busy(1_500, mapOf(1_200 to "ABC123"))
        var asked = 0
        val counted: suspend (Long?, Int) -> List<FrigateEvent>? = { b, l -> asked++; frigate(all)(b, l) }
        val first = searchBack("ABC123", fetchPage = counted)!!
        assertEquals(emptyList<FrigateEvent>(), first.found)
        assertEquals(10, asked)
        val second = searchBack("ABC123", first.lookedBackTo, fetchPage = counted)!!
        assertEquals(listOf("e1200"), second.found.map { it.id })
        assertNull(second.lookedBackTo)
    }

    @Test fun withoutTextTheListGoesOnWhereItStopped(): Unit = runBlocking {
        val all = busy(250)
        var asked = 0
        var result = searchBack("") { b, l -> asked++; frigate(all)(b, l) }!!
        assertEquals(1, asked)
        val shown = result.found.toMutableList()
        while (result.lookedBackTo != null) {
            result = searchBack("", result.lookedBackTo, fetchPage = frigate(all))!!
            shown += result.found
        }
        assertEquals(all.map { it.id }, shown.map { it.id }.distinct())
    }

    @Test fun eventsInTheSameSecondAreNotSkipped(): Unit = runBlocking {
        val all = List(150) { event(it, 1_000_000.0 - it * 0.3) }
        assertEquals(150, searchBack("gate", fetchPage = frigate(all))!!.let { it.found + searchBack("gate", it.lookedBackTo, fetchPage = frigate(all))!!.found }.distinct().size)
    }

    @Test fun aSecondWithTooManyEventsDoesNotHoldUpTheSearch(): Unit = runBlocking {
        val all = List(150) { event(it, 1_000_000.5) } + event(999, 999_000.0, "ABC123")
        assertEquals(listOf("e999"), searchBack("ABC123", fetchPage = frigate(all))!!.found.map { it.id })
    }

    @Test fun aLostConnectionIsNotTheSameAsNothingFound(): Unit = runBlocking {
        assertNull(searchBack("ABC123") { _, _ -> null })
        // What was found before the break is kept, and the rest can still be asked for.
        var asked = 0
        val all = busy(300, mapOf(5 to "ABC123"))
        val cut = searchBack("ABC123") { b, l -> if (++asked == 2) null else frigate(all)(b, l) }!!
        assertEquals(listOf("e5"), cut.found.map { it.id })
        assertEquals(1_000_000L - 99 * 60, cut.lookedBackTo)
    }

    @Test fun vehiclesAreMoreThanCars() {
        assertTrue(EventKind.VEHICLES.labels.containsAll(listOf("car", "truck", "motorcycle", "bus")))
    }

    /** Frigate keeps the plate on the car's own event. One labelled license_plate only exists on some set-ups. */
    @Test fun platesAreFoundOnTheVehicleTheyWereReadFrom(): Unit = runBlocking {
        assertTrue("car" in EventKind.PLATES.labels)
        val all = busy(300, mapOf(3 to "ABC123", 250 to "XYZ789")) + event(400, 900_000.0).copy(label = "license_plate")
        assertEquals(listOf("e3", "e250", "e400"), searchBack("", kind = EventKind.PLATES, fetchPage = frigate(all))!!.found.map { it.id })
    }

    @Test fun aWholeBusyDayIsRead(): Unit = runBlocking {
        val day = searchBack("", 1_000_001L, enough = Int.MAX_VALUE, fetchPage = frigate(busy(700)))!!
        assertEquals(700, day.found.size)
        assertNull(day.lookedBackTo)
    }

    @Test fun textIsLookedForInEverythingTheTabShows() {
        val ev = event(1, 1.0, "ABC123").copy(subLabel = "Sam", description = "White van", zones = listOf("driveway"))
        listOf("front gate", "FRONT_GATE", "car", "sam", "c12", "van", "drive", "").forEach { assertTrue(it, eventMatches(ev, it)) }
        assertFalse(eventMatches(ev, "back door"))
    }
}
