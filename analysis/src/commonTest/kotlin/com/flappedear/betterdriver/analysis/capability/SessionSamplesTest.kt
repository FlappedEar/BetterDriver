@file:Suppress("MagicNumber") // A made-up recording and what is read from it.

package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.StandardGravity
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.weather.Surface
import com.flappedear.betterdriver.recorder.GnssChannels
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A recorded session as [CarSamples]: a made-up car driving east up a steady 5 % hill for a
 * minute, speeding up twice at 0.2 g and braking twice at 0.8 g of tyre (0.85 g in the speed),
 * with a 20 Hz receiver, a 50 Hz accelerometer and the pedals at 5 Hz, the brake silent for 2.5 s.
 */
class SessionSamplesTest {
    private val hill = 0.05

    /** The tyres' acceleration along the road at [t], in g. */
    private fun tyreG(t: Double): Double = when {
        t in 5.0..15.0 || t in 35.0..45.0 -> 0.2
        t in 20.0..23.0 || t in 50.0..53.0 -> -0.8
        else -> hill
    }

    private fun braking(t: Double) = tyreG(t) < 0.0

    /** Speed and distance every millisecond from a start at 20 m/s. */
    private val speed = DoubleArray(60_001)
    private val distance = DoubleArray(60_001)

    init {
        speed[0] = 20.0
        for (i in 1..60_000) {
            speed[i] = speed[i - 1] + (tyreG((i - 1) / 1000.0) - hill) * StandardGravity / 1000
            distance[i] = distance[i - 1] + speed[i - 1] / 1000
        }
    }

    /** A channel sampled [hz] times a second for the minute, [value] by the millisecond, without the times [lost]. */
    private fun channel(
        name: String,
        unit: String,
        hz: Int,
        lost: ClosedFloatingPointRange<Double>? = null,
        value: (Int) -> Double,
    ): TelemetryChannel {
        val millis = (0..60 * hz).map { it * 1000 / hz }.filter { lost == null || it / 1000.0 !in lost }
        val times = DoubleArray(millis.size) { millis[it] / 1000.0 }
        return TelemetryChannel(name, times, DoubleArray(millis.size) { value(millis[it]) }, unit)
    }

    private fun session(accelerometer: Boolean): TelemetrySession {
        val channels = listOfNotNull(
            // Just off 0°, 0°: nowhere, and a degree of longitude there is 111 319.5 m.
            channel("lat", "", 20) { 0.01 },
            channel("lon", "", 20) { 0.01 + distance[it] / 111_319.5 },
            channel("kmh", "km/h", 20) { speed[it] * 3.6 },
            channel(GnssChannels.ALT_M.name, "m", 20) { 100.0 + hill * distance[it] },
            channel("forward", "g", 50) { tyreG(it / 1000.0) }.takeIf { accelerometer },
            channel("left", "g", 50) { 0.0 }.takeIf { accelerometer },
            channel("brake", "%", 5, lost = 49.0..51.5) { if (braking(it / 1000.0)) 60.0 else 0.0 },
            channel("pedal", "%", 5) { if (tyreG(it / 1000.0) == 0.2) 100.0 else 10.0 },
        ).associateBy { it.name }
        val aliases = mapOf(
            Aliases.LATITUDE to "lat", Aliases.LONGITUDE to "lon", Aliases.SPEED to "kmh",
            Aliases.BRAKE to "brake", Aliases.THROTTLE to "pedal",
        ) + if (accelerometer) {
            mapOf(Aliases.LONGITUDINAL_ACCELERATION to "forward", Aliases.LATERAL_ACCELERATION to "left")
        } else {
            emptyMap()
        }
        return TelemetrySession(channels, aliases)
    }

    private fun CarSamples.at(seconds: Double) = timeSeconds.indexOfFirst { it >= seconds - 1e-6 }

    @Test
    fun theSamplesAreOnTheGnssClockWithTheCarsChannelsReadOntoIt() {
        val samples = assertNotNull(carSamplesOf(session(accelerometer = true)))
        assertEquals(0.05, samples.stepSeconds, 1e-9)
        assertEquals(LongitudinalSource.Accelerometer, samples.longitudinalSource)
        val mid = samples.at(21.5)
        assertEquals(21.5, samples.timeSeconds[mid], 1e-6)
        assertEquals(speed[21_500], samples.speedMps[mid], 0.01)
        // The accelerometer feels the tyres: 0.8 g, not the 0.85 g the speed shows up the hill.
        assertEquals(-0.8, samples.longitudinalG[mid], 0.01)
        assertEquals(0.0, samples.lateralG[mid], 0.01)
        assertEquals(100.0 + hill * distance[21_500], samples.altitudeMeters!![mid], 0.01)
        // The pedals come at 5 Hz and are read at the receiver's 20 Hz.
        assertEquals(1.0, samples.brake!![mid])
        assertEquals(0.0, samples.brake!![samples.at(10.0)])
        assertEquals(1.0, samples.throttle!![samples.at(10.0)], 1e-9)
        assertEquals(0.1, samples.throttle!![samples.at(17.0)], 1e-9)
        // The brake was silent from 49 to 51.5 s: nothing is made up across it, braking or not.
        for (t in listOf(49.2, 50.5, 51.3)) assertTrue(samples.brake!![samples.at(t)].isNaN(), "at $t")
        assertEquals(1.0, samples.brake!![samples.at(52.0)])
        assertEquals(0.0, samples.brake!![samples.at(48.5)])
    }

    @Test
    fun withoutAnAccelerometerTheSpeedIsUsedAndTheHillTakenOut() {
        val felt = assertNotNull(carSamplesOf(session(accelerometer = true)))
        val seen = assertNotNull(carSamplesOf(session(accelerometer = false)))
        assertEquals(LongitudinalSource.Speed, seen.longitudinalSource)
        assertEquals(-0.85, seen.longitudinalG[seen.at(21.5)], 0.01)
        val dry = Conditions(Surface.Dry)
        fun braking(samples: CarSamples) = estimateCapability(samples, dry, "s", 0L)
        val models = listOf(braking(felt), braking(seen))
        for (model in models) {
            assertTrue(model.gradeCorrected && model.brakeConfirmed && model.driveConfirmed)
            // Only the first braking has the pedal throughout. The hill is in neither model's level: 0.8 g in
            // the bands it brakes through, less in the two it only begins and ends in.
            val levels = model.pools.flatMap { it.brake.top }.map { it.value }
            assertTrue(levels.count { abs(it - 0.8) < 0.02 } >= 3 && levels.all { it < 0.82 }, "$levels")
            val pulls = model.pools.flatMap { it.drive.top }.map { it.value }
            assertTrue(pulls.isNotEmpty() && pulls.all { abs(it - 0.2) < 0.02 }, "$pulls")
        }
        // Without the height the same recording keeps the hill in its braking, and says so.
        val flat = CarSamples(
            seen.timeSeconds, seen.speedMps, seen.longitudinalG, seen.lateralG,
            brake = seen.brake, throttle = seen.throttle,
        )
        val uncorrected = estimateCapability(flat, dry, "s", 0L)
        assertFalse(uncorrected.gradeCorrected)
        assertEquals(0.85, uncorrected.pools.flatMap { it.brake.top }.maxOf { it.value }, 0.02)
    }

    @Test
    fun aSessionWithoutPositionsHasNoSamples() {
        val kmh = TelemetryChannel("kmh", doubleArrayOf(0.0, 1.0), doubleArrayOf(50.0, 50.0), "km/h")
        assertNull(carSamplesOf(TelemetrySession(mapOf("kmh" to kmh), mapOf(Aliases.SPEED to "kmh"))))
    }
}
