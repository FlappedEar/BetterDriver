@file:Suppress("MagicNumber", "LongParameterList")

package com.flappedear.betterdriver.timing

import com.flappedear.betterdriver.recorder.Provenance
import com.flappedear.betterdriver.timing.steering.CornerPhase
import com.flappedear.betterdriver.timing.steering.DynamicsKind
import com.flappedear.betterdriver.timing.steering.MotionAxis
import com.flappedear.betterdriver.timing.steering.MotionFrame
import com.flappedear.betterdriver.timing.steering.MotionReading
import com.flappedear.betterdriver.timing.steering.MotionSource
import com.flappedear.betterdriver.timing.steering.PossibleCause
import com.flappedear.betterdriver.timing.steering.SteerSample
import com.flappedear.betterdriver.timing.steering.SteeringModel
import com.flappedear.betterdriver.timing.steering.SteeringSource
import com.flappedear.betterdriver.timing.steering.Support
import com.flappedear.betterdriver.timing.steering.motionBinding
import com.flappedear.betterdriver.timing.steering.steeringPass
import com.flappedear.betterdriver.timing.steering.wheelForBend
import com.flappedear.betterdriver.timing.steering.withUnwindObservation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic observations with a controlled change in the car's response. No labelled real slips here. */
class DynamicsDetectorTest {
    private val fixture = SteeringModel("fixture", 18.0, 3.0, SteeringSource.VerifiedProfile)
    private val sides = listOf(1.0, -1.0)

    @Test
    fun `extra wheel at unchanged curvature is localised without an elapsed time target`() {
        val phases = mapOf(6 to CornerPhase.Entry, 20 to CornerPhase.Middle, 32 to CornerPhase.Exit)
        for (model in listOf(SteeringModel.Frs, fixture)) for (side in sides) {
            for ((onset, phase) in phases) {
                val trace = List(41) { i ->
                    val base = wheelForBend(0.025, model.ratio, model.wheelbaseMeters)
                    val wheel = base + if (i in onset..onset + 4) 20.0 else 0.0
                    SteerSample(i * 2.0, side * wheel, side * 0.025, i * 50_000L, speedKmh = 72.0)
                }
                val pass = assertNotNull(steeringPass(trace, side > 0, model, 40.0))
                val event = pass.observations.single { it.kind == DynamicsKind.Understeer }
                assertEquals(phase, event.phase)
                assertEquals(onset * 50_000L, event.startUs)
                assertEquals(onset * 2.0, event.alongMeters)
                assertEquals(200_000L, event.durationUs)
                assertEquals(20.0, assertNotNull(event.evidence.excessDeg), 1e-6)
                assertEquals(model, event.evidence.geometry)
                assertEquals(Support.Low, event.support)
                assertNotNull(event.proposal)
                val unknown = assertNotNull(steeringPass(trace, side > 0, null, 40.0))
                assertNull(unknown.pushDeg)
                assertTrue(unknown.observations.none { it.kind == DynamicsKind.Understeer })
            }
        }
    }

    private fun slide(
        side: Double,
        cause: PossibleCause,
        source: MotionSource = MotionSource.Inertial,
        stale: Boolean = false,
        brakeKnown: Boolean = true,
    ) = List(36) { i ->
        val escaping = i in 12..17
        val wheel = side * if (escaping) -12.0 else 48.0
        val accel = cause == PossibleCause.Acceleration
        val gas = when (cause) {
            PossibleCause.Acceleration -> if (i < 9) 0.0 else 65.0
            PossibleCause.Lift -> if (i < 9) 65.0 else 0.0
            else -> 0.0
        }
        val readings = mutableMapOf(
            MotionAxis.WheelDeg to MotionReading(wheel, 0, MotionSource.Wheel),
            MotionAxis.ThrottlePct to MotionReading(gas, 0, MotionSource.Pedals),
            MotionAxis.YawDps to MotionReading(side * 65.0, if (stale) 300_000 else 0, source),
            MotionAxis.Rpm to MotionReading(4300.0, 0, MotionSource.Transmission),
            MotionAxis.Gear to MotionReading(3.0, 0, MotionSource.Transmission),
        )
        if (brakeKnown) {
            val pressure = if (cause == PossibleCause.Braking) 18.0 else 0.0
            readings[MotionAxis.BrakeBar] = MotionReading(pressure, 0, MotionSource.Pedals)
        }
        SteerSample(
            i * 2.0, wheel, side * 0.025, i * 50_000L,
            speedKmh = if (accel) 72.0 + i else 95.0 - i, motion = MotionFrame(readings),
        )
    }

    @Test
    fun `excess body rotation and independent pedal evidence distinguish brake lift and power`() {
        for (side in sides) for (cause in PossibleCause.entries) {
            val pass = assertNotNull(steeringPass(slide(side, cause), side > 0, apexAlong = 40.0))
            val event = pass.observations.single()
            assertEquals(DynamicsKind.Oversteer, event.kind)
            assertEquals(cause, event.cause)
            assertEquals(Support.Moderate, event.support)
            assertEquals(CornerPhase.Entry, event.phase)
            assertEquals(250_000L, event.durationUs)
            assertNotNull(event.evidence.rotationExcessDps)
            assertNotNull(event.evidence.wheelRateDps)
            assertNotNull(event.proposal)
            assertTrue(pass.stabilityHold)
        }
    }

    @Test
    fun `stale repeated or GPS derived yaw cannot substantiate a slide`() {
        val cause = PossibleCause.Acceleration
        val repeated = slide(1.0, cause).mapIndexed { i, p ->
            val copy = p.motion!!.readings.toMutableMap()
            copy[MotionAxis.YawDps] = MotionReading(65.0, (i - 12) * 50_000L, MotionSource.Inertial)
            p.copy(motion = MotionFrame(copy))
        }
        for (trace in listOf(
            repeated, slide(1.0, cause, stale = true), slide(1.0, cause, MotionSource.Derived),
            slide(1.0, cause, MotionSource.Navigation), slide(1.0, cause).map { it.copy(motion = null) },
        )) {
            val event = assertNotNull(steeringPass(trace, true)).observations.single()
            assertEquals(DynamicsKind.OppositeLock, event.kind)
            assertEquals(PossibleCause.Unknown, event.cause)
            assertEquals(Support.Low, event.support)
        }
        val noBrake = slide(1.0, cause, brakeKnown = false)
        val rotation = assertNotNull(steeringPass(noBrake, true)).observations.single()
        assertEquals(DynamicsKind.Oversteer, rotation.kind)
        assertEquals(PossibleCause.Unknown, rotation.cause)
    }

    @Test
    fun `independent course crosses zero and wheel speeds supply context without declaring the driven axle`() {
        fun read(origin: MotionSource) = slide(1.0, PossibleCause.Lift).map { point ->
            val values = point.motion!!.readings.toMutableMap()
            values.remove(MotionAxis.YawDps)
            values[MotionAxis.BodyDeg] = MotionReading(3.0, 0, MotionSource.Inertial)
            values[MotionAxis.CourseDeg] = MotionReading(357.0, 0, origin)
            values[MotionAxis.FrontLeftKmh] = MotionReading(70.0, 0, MotionSource.WheelSpeeds)
            values[MotionAxis.FrontRightKmh] = MotionReading(72.0, 0, MotionSource.WheelSpeeds)
            values[MotionAxis.RearLeftKmh] = MotionReading(73.0, 0, MotionSource.WheelSpeeds)
            values[MotionAxis.RearRightKmh] = MotionReading(75.0, 0, MotionSource.WheelSpeeds)
            point.copy(motion = MotionFrame(values))
        }
        val body = assertNotNull(steeringPass(read(MotionSource.Navigation), true)).observations.single()
        assertEquals(6.0, body.evidence.bodyCourseDeg)
        assertEquals(3.0, body.evidence.rearFrontKmh)
        assertEquals(PossibleCause.Lift, body.cause)
        val duplicate = assertNotNull(steeringPass(read(MotionSource.Inertial), true)).observations.single()
        assertEquals(DynamicsKind.OppositeLock, duplicate.kind)
    }

    @Test
    fun `different partial signals cannot combine and a late rotation keeps its own onset`() {
        val trace = slide(1.0, PossibleCause.Braking)
        fun delayed(first: Int) = trace.mapIndexed { i, point ->
            val values = point.motion!!.readings.toMutableMap()
            if (i < first) values.remove(MotionAxis.YawDps)
            if (i == 14 || i == 15) {
                values[MotionAxis.BodyDeg] = MotionReading(7.0, 0, MotionSource.Inertial)
                values[MotionAxis.CourseDeg] = MotionReading(0.0, 0, MotionSource.Navigation)
            }
            point.copy(motion = MotionFrame(values))
        }
        val partial = assertNotNull(steeringPass(delayed(16), true)).observations.single()
        assertEquals(DynamicsKind.OppositeLock, partial.kind)
        val sustained = assertNotNull(steeringPass(delayed(15), true)).observations.single()
        assertEquals(DynamicsKind.Oversteer, sustained.kind)
        assertEquals(750_000L, sustained.startUs)
        assertEquals(100_000L, sustained.durationUs)
    }

    @Test
    fun `two corrections late opening and opposite lock yield at most one proposal`() {
        fun read(open: Int, edits: Boolean) = assertNotNull(steeringPass(List(41) { i ->
            val wheel = when {
                edits && i in 30..35 -> -12.0
                i >= open -> 15.0
                edits && (i in 6..9 || i in 14..17) -> 53.0
                else -> 70.0
            }
            SteerSample(i * 2.0, wheel, 0.018, i * 50_000L)
        }, true))
        val earlier = read(21, false)
        val pass = read(26, true).withUnwindObservation(earlier)
        assertEquals(2, pass.corrections)
        assertTrue(pass.observations.any { it.kind == DynamicsKind.Corrections })
        val late = pass.observations.single { it.kind == DynamicsKind.LateUnwind }
        assertEquals(10.0, late.evidence.lateMeters)
        assertEquals(250_000L, late.durationUs)
        assertEquals(DynamicsKind.OppositeLock, pass.observations.single { it.proposal != null }.kind)
        assertTrue(earlier.observations.isEmpty())
    }

    @Test
    fun `single throttle glitch and duplicate brake packet leave the context unknown`() {
        val throttle = slide(1.0, PossibleCause.Lift).mapIndexed { i, p ->
            val values = p.motion!!.readings.toMutableMap()
            values[MotionAxis.ThrottlePct] = MotionReading(if (i == 12) 0.0 else 65.0, 0, MotionSource.Pedals)
            p.copy(motion = MotionFrame(values))
        }
        val brake = slide(1.0, PossibleCause.Braking).mapIndexed { i, p ->
            val values = p.motion!!.readings.toMutableMap()
            values[MotionAxis.BrakeBar] = MotionReading(18.0, (i - 11) * 50_000L, MotionSource.Pedals)
            p.copy(motion = MotionFrame(values))
        }
        for (samples in listOf(throttle, brake)) {
            val result = assertNotNull(steeringPass(samples, true)).observations.single()
            assertEquals(DynamicsKind.Oversteer, result.kind)
            assertEquals(PossibleCause.Unknown, result.cause)
        }
    }

    @Test
    fun `a device gyro needs consistent earlier scale and polarity in each direction`() {
        for (side in sides) {
            fun read(flipped: Boolean) = slide(side, PossibleCause.Braking).mapIndexed { i, point ->
                val values = point.motion!!.readings.toMutableMap()
                values.remove(MotionAxis.YawDps)
                val gyro = when {
                    i >= 12 -> -side * 65.0
                    flipped && i % 2 == 0 -> side * 36.0
                    else -> -side * 36.0
                }
                values[MotionAxis.DeviceZDps] = MotionReading(gyro, 0, MotionSource.Inertial)
                point.copy(motion = MotionFrame(values))
            }
            val calibrated = assertNotNull(steeringPass(read(false), side > 0)).observations.single()
            assertEquals(DynamicsKind.Oversteer, calibrated.kind)
            val conflicting = assertNotNull(steeringPass(read(true), side > 0)).observations.single()
            assertEquals(DynamicsKind.OppositeLock, conflicting.kind)
        }
    }

    @Test
    fun `opposing acceleration or throttle evidence prevents any pedal attribution`() {
        for (side in sides) {
            val trace = slide(side, PossibleCause.Lift).map { point ->
                val values = point.motion!!.readings.toMutableMap()
                values[MotionAxis.ForwardG] = MotionReading(0.35, 0, MotionSource.Inertial)
                point.copy(motion = MotionFrame(values))
            }
            val event = assertNotNull(steeringPass(trace, side > 0)).observations.single()
            assertEquals(DynamicsKind.Oversteer, event.kind)
            assertEquals(PossibleCause.Unknown, event.cause)
        }
    }

    @Test
    fun `signal contracts reject wrong units time travel and dependent orientation`() {
        val can = Provenance.MEASURED_CAN
        assertNull(motionBinding("steering_angle", "rad", can))
        assertNull(motionBinding("yaw", "rad", can))
        assertNull(motionBinding("heading", "deg", can))
        val gps = Provenance.MEASURED_GPS
        val yaw = assertNotNull(motionBinding("yaw_rate_left", "deg/s", gps))
        assertEquals(MotionSource.Derived, yaw.reading(55.0, 0)?.source)
        val heading = assertNotNull(motionBinding("course_left", "deg", gps))
        assertEquals(MotionSource.Navigation, heading.reading(90.0, 0)?.source)
        assertNull(motionBinding("course_left", "deg", can))
        val pedal = assertNotNull(motionBinding("throttle", "fraction", can))
        assertEquals(60.0, pedal.reading(0.6, 40_000)?.value)
        assertNull(pedal.reading(Double.NaN, 0))
        assertNull(pedal.reading(0.6, -1))
        assertNull(pedal.reading(0.6, 200_000))
        val g = assertNotNull(motionBinding("accel_left", "m/s2", Provenance.FUSED))
        assertEquals(MotionSource.Derived, g.reading(9.80665, 0)?.source)
        val frame = slide(-1.0, PossibleCause.Lift).first().motion!!
        assertEquals(frame, MotionFrame.read(frame.packet()))
    }
}
