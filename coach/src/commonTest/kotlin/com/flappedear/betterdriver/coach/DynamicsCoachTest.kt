@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.timing.steering.DynamicsKind
import com.flappedear.betterdriver.timing.steering.PossibleCause
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.SteeringPass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic VBD-shaped input. No claim about the grip of any particular simulator car. */
class DynamicsCoachTest {
    @Test
    fun `a missing steering packet or a different corner cannot resolve instability`() {
        val wheel = SteeringPass(70.0, 130.0, 50.0, 160.0, 0, true, null, continuous = true)
        val unstable = CornerPass(2, 4, 80.0, 120.0, 105.0, 75.0, 5_000_000L, steering = wheel)
        val clean = unstable.copy(lap = 5, steering = wheel.copy(countersteer = false))
        val guard = StabilityGuard()
        guard.observe(unstable, false)
        guard.observe(clean.copy(corner = 1), false)
        guard.observe(clean.copy(steering = null), false)
        guard.observe(clean.copy(gapMicros = 2_000_000L), false)
        guard.observe(clean, true)
        assertTrue(guard.active)
        assertFalse(guard.allows(2, clean, exercise = false))
        assertFalse(guard.allows(2, unstable, exercise = true))
        guard.observe(clean, false)
        assertFalse(guard.active)
        val legacy = Cue(1, 0, 4, CueKind.Corner, "legacy", 2, Advice.Steer(SteerAdvice.Oversteer), unstable)
        val result = CoachEvents.Result(1, clean, true, 50_000L, Confidence.HIGH)
        val reviewed = ReviewedCue(legacy, result)
        assertNull(reviewed.result)
        assertEquals(50_000L, reviewed.timedResult?.gainMicros)
    }

    @Test
    fun `a counter on identical laps is recorded before time filtering and never spoken`() {
        val sim = SimCircuit()
        val track = sim.track()
        val drive = sim.drive(List(5) { SimCircuit.Pace() }, rateHz = 20)
        val laps = tracedLaps(track, drive.fixes.asSequence())
        val reference = assertNotNull(buildReference(track, listOf(SessionLaps("previous", laps))))
        val session = CoachSession(CoachSettings(Verbosity.Full, learningLaps = 0), track, reference)
        val speech = mutableListOf<String>()
        val events = drive.fixes.flatMapIndexed { i, fix ->
            val toApex = drive.distance[i].mod(sim.length) - sim.apexes[1]
            val wheel = when (toApex) {
                in -30.0..5.0 -> 55.0
                in 5.0..10.0 -> 20.0
                in 10.0..24.0 -> -12.0
                else -> 0.0
            }
            val input = fix.copy(steerDeg = wheel, throttlePct = 60.0, rpm = 4100.0)
            session.onFix(input, input.tMicros) { speech.add(it) }.events
        }
        val records = events.filter { it.kind == CoachEvents.DYNAMICS }.map {
            val log = assertNotNull(DynamicsLog.parse(it.text))
            assertTrue(log.observation.startUs <= it.tMicros)
            log
        }
        assertTrue(records.isNotEmpty())
        assertTrue(records.all { it.corner == 2 && it.observation.kind == DynamicsKind.OppositeLock })
        assertTrue(records.all { it.observation.cause == PossibleCause.Unknown })
        assertTrue(records.all { it.observation.evidence.channels != null })
        assertTrue(records.mapNotNull { it.observation.proposal }.none { it in speech })
        assertTrue(events.filter { it.kind == CoachEvents.CUE }.none { "steer_less" in it.text })
        val cues = events.mapNotNull { CoachEvents.parseCue(it.tMicros, it.text) }.filter { it.corner == 2 }
        assertTrue(cues.flatMap { it.asked }.none {
            it is Advice.CarrySpeed || it is Advice.BrakeLater ||
                (it is Advice.Steer && it.what == SteerAdvice.Oversteer)
        })
        assertEquals(null, DynamicsLog.parse("legacy"))
    }
}
