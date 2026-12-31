package com.flappedear.betterdriver.analysis.takeaways

import com.flappedear.betterdriver.analysis.corners.CornerPass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// FBBD-531: the passes of corners from Arek's drive of 2026-12-02 (Hungaroring, F4), as his own summary
// of it reads them.
class DriveTakeawaysTest {
    private fun pass(lap: Int, seconds: Double?, minKmh: Double? = 100.0, braking: Double? = 50.0) = CornerPass(
        lapIndex = lap - 1,
        lapNumber = lap,
        entryTime = lap * 100.0,
        exitTime = lap * 100.0 + (seconds ?: 1.0),
        seconds = seconds,
        brakingTime = null,
        brakingBeforeEntryMeters = braking,
        brakingInferred = false,
        minimumSpeed = minKmh,
        speedUnit = "km/h",
    )

    @Test
    fun aProblemThatDidNotComeBackIsOneOff() {
        // Turn 5: understeer on lap 4 (7.98 s), the best pass on lap 5 (7.38 s), fine after.
        val c = cornerTakeaway(
            "c5", "Corner 5",
            listOf(7.62, 7.60, 7.55, 7.98, 7.38, 7.50, 7.45, 7.47).mapIndexed { i, s -> pass(i + 1, s) },
        )!!
        assertEquals(4, c.firstProblem?.lapNumber)
        assertEquals(false, c.recurred)
        assertEquals(5, c.best.lapNumber)
        assertTrue(c.incidents.isEmpty())
        assertEquals(TakeawayLesson.OneOff, c.lesson)
    }

    @Test
    fun incidentsOnTwoLapsComeFirst() {
        // Turn 1: stopped twice (+4.4 s each), else about 9.2 s.
        val one = cornerTakeaway(
            "c1", "Corner 1",
            listOf(9.15, 9.30, 13.53, 13.58, 9.36, 9.25).mapIndexed { i, s -> pass(i + 1, s) },
        )!!
        assertEquals(listOf(3, 4), one.incidents.map { it.lapNumber })
        assertEquals(true, one.recurred)
        assertEquals(TakeawayLesson.NoIncidents, one.lesson)
        assertEquals(13.53 + 13.58 - 2 * 9.275, one.incidentLossSeconds, 1e-9)

        // Turn 13: the best pass carried 96 km/h against the usual 91.
        val thirteen = cornerTakeaway(
            "c13", "Corner 13",
            listOf(pass(1, 8.30, 91.0), pass(2, 8.0, 96.0), pass(3, 8.32, 91.0), pass(4, 8.35, 90.0)),
        )!!
        assertEquals(TakeawayLesson.CarrySpeed, thirteen.lesson)
        assertEquals(96.0 - 91.0, thirteen.speedGain!!, 1e-9)

        val steady = cornerTakeaway("c2", "Corner 2", listOf(5.0, 5.02, 5.03).mapIndexed { i, s -> pass(i + 1, s) })!!
        assertEquals(TakeawayLesson.Steady, steady.lesson)

        // Turn 14: one crash, else close to the best: listed among the incidents, no lesson of its own.
        val fourteen = cornerTakeaway(
            "c14", "Corner 14",
            listOf(7.80, 7.74, 19.24, 7.83).mapIndexed { i, s -> pass(i + 1, s) },
        )!!
        val drive = DriveTakeaways(listOf(one, steady, thirteen, fourteen, one.copy(cornerId = "c3")))
        assertEquals(listOf("c1", "c13"), drive.lessons.map { it.cornerId })
    }

    @Test
    fun anIncidentDoesNotBecomeTheTargetOrHaveNegativeCost() {
        val turns = listOf(pass(1, 7.0, 14.0), pass(2, 7.3, 25.0), pass(3, 7.4, 24.0))
        val turn = assertNotNull(cornerTakeaway("c2", "Corner 2", turns.reversed()))
        assertEquals(2, turn.best.lapNumber)
        assertEquals(7.35, assertNotNull(turn.typicalSeconds), 1e-9)
        assertEquals(1, turn.incidents.single().lapNumber)
        assertEquals(7.0, turn.incidentsToReview.single().seconds)
        assertEquals(0.0, turn.incidentLossSeconds)
        assertTrue(turn.passes.all { it.lossSeconds >= 0.0 })
    }

    @Test
    fun aSuspectPassDoesNotOffsetAnotherIncidentOrMakeGoodPassesLookSlow() {
        val passes = listOf(pass(1, 2.0, 0.0), pass(2, 7.3), pass(3, 7.4), pass(4, 9.0))
        val turn = assertNotNull(cornerTakeaway("c2", "Corner 2", passes))
        assertEquals(2, turn.best.lapNumber)
        assertEquals(listOf(1, 4), turn.incidents.map { it.lapNumber })
        assertEquals(1.65, turn.incidentLossSeconds, 1e-9)
    }

    @Test
    fun comparableSlowHairpinsAreCleanButStopsAloneGiveNoReference() {
        val stops = listOf(pass(1, 9.0, 0.0), pass(2, 9.2, 4.0))
        assertNull(cornerTakeaway("c2", "Hairpin", stops))
        assertNull(cornerTakeaway("c2", "Hairpin", listOf(pass(1, 2.0, 14.0), pass(2, 8.1, 13.0))))
        val slow = listOf(pass(3, 8.0, 13.0), pass(4, 8.1, 14.0), pass(5, 8.2, 12.0))
        val turn = assertNotNull(cornerTakeaway("c2", "Hairpin", stops + slow))
        assertEquals(3, turn.best.lapNumber)
        assertEquals(8.1, turn.typicalSeconds)
        assertEquals(listOf(1, 2), turn.incidents.map { it.lapNumber })
    }

    @Test
    fun checkDurationsAndConvertEachSpeedBeforeComparing() {
        val turns = listOf(
            pass(1, Double.NaN), pass(2, 0.0), pass(3, -1.0), pass(4, 3.0, Double.NaN),
            pass(5, 7.0, 1.0).copy(speedUnit = "mph"),
            pass(6, 7.4, 10.0).copy(speedUnit = "m/s"), pass(7, 7.4, 36.0),
        )
        val turn = assertNotNull(cornerTakeaway("c2", "Corner 2", turns))
        assertEquals(6, turn.best.lapNumber)
        assertEquals(5, turn.incidents.single().lapNumber)
        assertEquals(0.0, assertNotNull(turn.speedGain), 1e-9)
    }

    @Test
    fun aSharedUnconvertedUnitKeepsTheOriginalMeasurements() {
        for (unit in listOf("kn", "")) {
            val laps = listOf(pass(1, 7.0, 12.0), pass(2, 7.1, 10.0)).map { it.copy(speedUnit = unit) }
            val corner = assertNotNull(cornerTakeaway("c2", "Corner 2", laps))
            assertEquals(unit, corner.speedUnit)
            assertEquals(12.0, corner.best.minimumSpeed)
            assertEquals(11.0, corner.typicalMinimumSpeed)
            assertEquals(1.0, corner.speedGain)
        }
    }

    @Test
    fun unsupportedUnitsAreNeverComparedWithKilometresPerHour() {
        val passes = listOf(pass(1, 7.3, 5.0).copy(speedUnit = "kn"), pass(2, 7.0, 25.0))
        val turn = assertNotNull(cornerTakeaway("c2", "Corner 2", passes))
        assertEquals(25.0, turn.best.minimumSpeed)
        assertNull(turn.speedGain)
    }

    @Test
    fun aStopIsAnIncidentWhateverTheTime() {
        val c = cornerTakeaway("c3", "Corner 3", listOf(pass(1, 3.0), pass(2, 3.5, minKmh = 4.0), pass(3, 3.05)))!!
        assertEquals(listOf(2), c.incidents.map { it.lapNumber })
        // One incident with clean passes after it: it did not come back.
        assertEquals(false, c.recurred)
    }

    @Test
    fun brakingLaterIsTheLessonWhenSpeedWasTheSame() {
        val c = cornerTakeaway(
            "c7", "Corner 7",
            listOf(pass(1, 6.30, braking = 60.0), pass(2, 6.0, braking = 48.0), pass(3, 6.35, braking = 61.0)),
        )!!
        assertEquals(12.0, c.brakingLater!!, 1e-9)
        assertEquals(TakeawayLesson.BrakeLater, c.lesson)
    }

    @Test
    fun untimedPassesAreLeftOut() {
        assertNull(cornerTakeaway("c9", "Corner 9", listOf(pass(1, null))))
        val c = assertNotNull(cornerTakeaway("c9", "Corner 9", listOf(pass(1, null), pass(2, 4.0))))
        assertEquals(1, c.passes.size)
        assertNull(c.typicalSeconds)
        assertNull(c.recurred)
    }
}
