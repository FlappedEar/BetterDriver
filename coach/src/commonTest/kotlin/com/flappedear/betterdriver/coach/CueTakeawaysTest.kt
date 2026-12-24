package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.analysis.corners.CornerPass
import com.flappedear.betterdriver.analysis.takeaways.DriveTakeaways
import com.flappedear.betterdriver.analysis.takeaways.cornerTakeaway
import com.flappedear.betterdriver.recorder.RecorderEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// FBBD-531: cues of Arek's drive of 2026-12-02 (Hungaroring, F4), from its coach log, laid over the
// track's corners by when they were driven, not by the number said (FBBD-527).
class CueTakeawaysTest {
    private fun pass(lap: Int, entry: Double, exit: Double) = CornerPass(
        lapIndex = lap - 1,
        lapNumber = lap,
        entryTime = entry,
        exitTime = exit,
        seconds = exit - entry,
        brakingTime = null,
        brakingBeforeEntryMeters = 50.0,
        brakingInferred = false,
        minimumSpeed = 100.0,
        speedUnit = "km/h",
    )

    private val events = listOf(
        RecorderEvent(
            514_416_667, CoachEvents.CUE,
            "seq=4 lap=5 kind=Corner corner=5 advice=steer_less also=throttle:-20:after=0 " +
                "before=4,2302.0,2381.6,152.5,86.0,7981280,-2.01,2355.2,5907276,70.1,2375.2,2355.0,2381.6,0,0,12.0 " +
                "target=3,2311.9,2388.6,169.0,82.0,7475031,0.00,2386.3,5233397,61.7,2387.5,2359.6,2392.0,0,0,-6.8 " +
                "zone_m=205.4 turn=5 conf=HIGH lang=pl say_ms=3800 " +
                "text=Piątka, uciekł przód, wolniej na wejściu, gaz w apeksie",
        ),
        RecorderEvent(
            524_316_667, CoachEvents.RESULT,
            "seq=4 corner=5 lap=5 improved=false gain_us=599264 " +
                "after=5,2303.3,2397.2,166.4,91.2,7382016,-0.98,2394.3,5298239,81.4,2384.8,2373.0,2391.9,0,0,29.3 " +
                "conf=HIGH",
        ),
        RecorderEvent(
            792_566_667, CoachEvents.CUE,
            "seq=11 lap=7 kind=Corner corner=10 advice=line:4:turn=Left " +
                "before=6,3692.4,3749.5,135.2,95.0,9399233,-3.23,,7252150,64.2,3786.8,3717.9,3812.0,2,0,13.9 " +
                "target=4,3684.9,3757.5,154.6,91.6,7902110,1.24,3747.2,5643057,68.8,3749.5,3723.9,,1,0,15.1 " +
                "zone_m=153.1 turn=10 conf=HIGH lang=pl say_ms=1800 text=Dziesiątka, ciaśniej w apeksie",
        ),
        RecorderEvent(
            801_616_667, CoachEvents.RESULT,
            "seq=11 corner=10 lap=7 improved=true gain_us=1479617 " +
                "after=7,3686.4,3759.6,154.0,91.1,7919616,-0.27,3747.6,5685265,60.2,3812.6,3804.0,,0,0,21.3 conf=HIGH",
        ),
        RecorderEvent(
            900_000_000, CoachEvents.CUE, "seq=12 lap=8 kind=LapTime lang=pl say_ms=1400 text=plus 1 dziesiąta",
        ),
    )

    private val drive = DriveTakeaways(
        listOf(
            cornerTakeaway("c4", "Corner 4", listOf(pass(4, 400.0, 403.0), pass(5, 511.0, 514.0)))!!,
            cornerTakeaway("c5", "Corner 5", listOf(pass(4, 405.0, 412.98), pass(5, 517.0, 524.38)))!!,
            cornerTakeaway("c10", "Corner 10", listOf(pass(6, 660.0, 663.1), pass(7, 770.0, 773.1)))!!,
            cornerTakeaway("c13", "Corner 13", listOf(pass(6, 684.0, 687.5), pass(7, 794.0, 797.5)))!!,
            cornerTakeaway("c14", "Corner 14", listOf(pass(6, 687.6, 691.5), pass(7, 797.6, 801.5)))!!,
        ),
    )

    @Test
    fun cuesGoToTheCornerDrivenWhenTheyWereMeasured() {
        val coached = CoachedTakeaways.of(drive, events, originMicros = 0)
        assertEquals(0, coached.unplaced)
        val five = coached.corner("c5")!!.cues.single()
        assertEquals(4, five.cue.cue.seq)
        assertEquals(4, five.before?.lapNumber)
        assertEquals(5, five.after.lapNumber)
        // T5, F4. The legacy 12.0, -6.8 and 29.3 degrees came from an unverified model.
        assertNull(five.cue.result)
        val timed = assertNotNull(five.cue.timedResult)
        assertNull(five.cue.cue.before?.steering?.pushDeg)
        assertNull(five.cue.cue.target?.steering?.pushDeg)
        assertNull(timed.after.steering?.pushDeg)
        // The VBD excerpt has no sample chronology, independent yaw or brake evidence.
        assertTrue(assertNotNull(timed.after.steering).observations.isEmpty())
        assertTrue(timed.after.dynamicsLog().isEmpty())
        assertEquals(81.4, timed.after.steering?.peakDeg)
        assertEquals(-0.98, timed.after.apexOffsetMeters)
        assertEquals(599_264L, timed.gainMicros)
        assertEquals(93_015L, assertNotNull(five.cue.cue.target).timeMicros - timed.after.timeMicros)
        assertEquals(CueVerdictTone.Plain, five.cue.card().tone)
        assertTrue(assertNotNull(five.cue.outcome()).contains("Brak danych"))
        assertNull(ReviewedCue(five.cue.cue, timed.copy(improved = true)).result)
        // "Dziesiątka" was measured over the track's turns 13 and 14, most of it in 14 (FBBD-527).
        assertTrue(coached.corner("c10")!!.cues.isEmpty())
        val fourteen = coached.corner("c14")!!.cues.single()
        assertEquals(10, fourteen.cue.cue.heardTurn)
        assertEquals(true, fourteen.cue.result?.improved)
        assertEquals(7, fourteen.after.lapNumber)
        assertEquals(6, fourteen.before?.lapNumber)
    }

    @Test
    fun aCueNoPassMatchesIsCounted() {
        val coached = CoachedTakeaways.of(drive, events, originMicros = 1_000_000_000)
        assertEquals(2, coached.unplaced)
        assertTrue(coached.corners.all { it.cues.isEmpty() })
    }
}
