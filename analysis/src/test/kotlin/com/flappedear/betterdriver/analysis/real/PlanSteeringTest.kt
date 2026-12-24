@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.analysis.real

import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.line.CornerAdvice
import com.flappedear.betterdriver.analysis.line.DayPlan
import com.flappedear.betterdriver.analysis.line.DayPlanStore
import com.flappedear.betterdriver.analysis.line.LapWheel
import com.flappedear.betterdriver.analysis.line.LineObservation
import com.flappedear.betterdriver.analysis.line.LinePlan
import com.flappedear.betterdriver.analysis.line.LinePlanStore
import com.flappedear.betterdriver.analysis.line.MotionProbe
import com.flappedear.betterdriver.analysis.line.PlanAdvice
import com.flappedear.betterdriver.analysis.line.PlanCorner
import com.flappedear.betterdriver.analysis.line.PlanPass
import com.flappedear.betterdriver.analysis.line.unresolved
import com.flappedear.betterdriver.analysis.line.whileStable
import com.flappedear.betterdriver.recorder.Provenance
import com.flappedear.betterdriver.timing.steering.CornerPhase
import com.flappedear.betterdriver.timing.steering.DynamicsEvent
import com.flappedear.betterdriver.timing.steering.DynamicsEvidence
import com.flappedear.betterdriver.timing.steering.DynamicsKind
import com.flappedear.betterdriver.timing.steering.Intensity
import com.flappedear.betterdriver.timing.steering.MotionAxis
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.SteeringModel
import com.flappedear.betterdriver.timing.steering.SteeringPass
import com.flappedear.betterdriver.timing.steering.Support
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class PlanSteeringTest {
    @TempDir
    lateinit var tmp: File

    private fun plan(model: SteeringModel?): LinePlan {
        val wheel = SteeringPass(70.1, 50.0, 10.0, 60.0, 1, false, 12.0, model)
        val before = PlanPass("s1", "", 4, 100.0, 7.98, steering = wheel)
        val target = before.copy(lapNumber = 3, seconds = 7.48, steering = wheel.copy(pushDeg = -6.8))
        val corner = PlanCorner(
            "c5", "T5", true, 0.0, 100.0, 0.50, before, target,
            PlanAdvice(steering = listOf(SteerAdvice.Less, SteerAdvice.Smoother)),
            confirming = target, typical = before,
        )
        return LinePlan(
            trackId = "track", sessionId = "s1", sessionStartUtcMillis = 1L,
            referenceLapNumber = 4, referenceLapSeconds = 100.0, laps = 4, sessions = 1, corners = listOf(corner),
        )
    }

    @Test
    fun `the line uses the latest packet at or before the station without interpolation or stale repeats`() {
        val wheel = TelemetryChannel(
            "obd_steering_angle", doubleArrayOf(1.0, 1.1), doubleArrayOf(42.0, -9.0), "deg", Provenance.MEASURED_CAN,
        )
        val session = TelemetrySession(mapOf(wheel.name to wheel), emptyMap())
        val probe = MotionProbe(session, wheel)
        fun at(t: Double) = probe.at(t)[MotionAxis.WheelDeg]
        assertNull(at(0.99))
        assertEquals(42.0, at(1.0)?.value)
        assertEquals(42.0, at(1.08)?.value)
        assertEquals(80_000L, at(1.08)?.ageUs)
        assertEquals(-9.0, at(1.1)?.value)
        assertEquals(0L, at(1.1)?.ageUs)
        assertNull(at(1.26))
    }

    @Test
    fun `a later incident supersedes the reference until another measured lap at pace`() {
        val wheel = assertNotNull(plan(null).corners.single().reference.steering).copy(continuous = true)
        val earlier = LapWheel(3, wheel, true)
        val caught = LapWheel(4, wheel.copy(countersteer = true), true)
        val gap = LapWheel(5, wheel.copy(continuous = false), true)
        val slow = LapWheel(6, wheel, false)
        val laps = listOf(earlier, caught, gap, slow)
        assertTrue(laps.unresolved())
        val risk = CornerAdvice(brakeMeters = 15.0, minimumSpeedKmh = 6.0)
        assertFalse(risk.whileStable(laps.unresolved()).any)
        val clear = laps + LapWheel(7, wheel, true)
        assertFalse(clear.unresolved())
        assertEquals(risk, risk.whileStable(clear.unresolved()))
    }

    @Test
    fun `legacy plans keep times and direct steering while modelled plans round trip`() {
        val sessions = LinePlanStore(File(tmp, "sessions").path)
        val days = DayPlanStore(File(tmp, "days").path)
        val old = plan(null)
        sessions.save(old)
        days.save(DayPlan(trackId = "track", day = "2026-12-02", sessionIds = listOf("s1"), plan = old))
        for (read in listOf(assertNotNull(sessions.get("track")), days.days("track").single().plan)) {
            val corner = read.corners.single()
            assertEquals(7.98, corner.reference.seconds)
            assertEquals(70.1, corner.reference.steering?.peakDeg)
            assertNull(corner.reference.steering?.pushDeg)
            assertNull(corner.target.steering?.pushDeg)
            assertNull(corner.confirming?.steering?.pushDeg)
            assertNull(corner.typical?.steering?.pushDeg)
            assertEquals(listOf<SteerAdvice>(SteerAdvice.Smoother), corner.advice.steering)
        }
        val event = DynamicsEvent(
            DynamicsKind.OppositeLock, CornerPhase.Exit, 420_000L, 72.0, 120_000L, Intensity.Mild,
            DynamicsEvidence(-7.0), Support.Low, proposal = "Kontra na wyjściu",
        )
        val modelled = plan(SteeringModel.Frs).copy(observations = listOf(LineObservation("c5", 7, event)))
        sessions.save(modelled)
        assertEquals(modelled, sessions.get("track"))
    }
}
