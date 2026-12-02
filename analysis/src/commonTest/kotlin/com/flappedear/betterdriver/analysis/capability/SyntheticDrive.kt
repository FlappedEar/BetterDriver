@file:Suppress("MagicNumber") // A made-up car and its made-up laps.

package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.data.StandardGravity
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A car whose envelope is known, for telemetry the estimate is checked against: braking and side
 * grip the same at every speed, a drive that falls with speed as drag takes it, and a [blend].
 */
class TrueCar(
    val brakeG: Double = 1.0,
    val leftG: Double = 0.95,
    val rightG: Double = 0.9,
    val blend: Double = 2.0,
    val driveAtRestG: Double = 0.42,
    val driveLossPerKmh: Double = 0.002,
) {
    fun driveG(kmh: Double): Double = driveAtRestG - driveLossPerKmh * kmh

    /** The same car on a surface with [share] of the grip, the engine held back as much. */
    fun onGrip(share: Double) =
        TrueCar(brakeG * share, leftG * share, rightG * share, blend, driveAtRestG * share, driveLossPerKmh * share)
}

/** One corner of a made-up lap: full throttle to [topKmh], brake and trail into a turn held at [cornerKmh]. */
class Turn(val cornerKmh: Double, val left: Boolean, val topKmh: Double)

/** How a made-up session is driven and recorded. */
@Suppress("LongParameterList") // Every way a test bends the drive, each with its default.
class DriveOptions(
    val hz: Double = 20.0,
    val laps: Int = 8,
    /** The share of every limit the driver uses on each lap (1: at the limit). */
    val use: (lap: Int) -> Double = { 1.0 },
    val noiseG: Double = 0.03,
    val seed: Int = 512,
    /** The sine of the road's grade, everywhere. */
    val sinGrade: Double = 0.0,
    /** Seconds off both pedals, slowing at [coastG], between the top speed and the braking. */
    val coastSeconds: Double = 0.0,
    val coastG: Double = 0.3,
    val turns: List<Turn> = Lap,
) {
    companion object {
        /** Corners in the middle of four speed bands, alternating sides: about 75 s a lap at the limit. */
        val Lap = listOf(
            Turn(50.0, true, 130.0), Turn(70.0, false, 150.0), Turn(90.0, true, 170.0), Turn(110.0, false, 150.0),
        )
    }
}

/** A made-up recording, as lists so a test can damage it, and what was driven in it. */
@Suppress("LongParameterList") // One list per quantity recorded.
class SyntheticDrive(
    val time: MutableList<Double> = mutableListOf(),
    val speed: MutableList<Double> = mutableListOf(),
    val along: MutableList<Double> = mutableListOf(),
    val across: MutableList<Double> = mutableListOf(),
    val height: MutableList<Double> = mutableListOf(),
    val brake: MutableList<Double> = mutableListOf(),
    val throttle: MutableList<Double> = mutableListOf(),
    /** When each corner was held, from and to, seconds. */
    val holds: MutableList<Pair<Double, Double>> = mutableListOf(),
    /** When each stretch of full throttle began. */
    val pulls: MutableList<Double> = mutableListOf(),
) {
    val size: Int get() = time.size

    fun samples(pedals: Boolean = true, altitude: Boolean = false) = CarSamples(
        time.toDoubleArray(), speed.toDoubleArray(), along.toDoubleArray(), across.toDoubleArray(),
        altitudeMeters = if (altitude) height.toDoubleArray() else null,
        brake = if (pedals) brake.toDoubleArray() else null,
        throttle = if (pedals) throttle.toDoubleArray() else null,
    )

    /** The index of the first sample at or after [seconds]. */
    fun indexAt(seconds: Double): Int = time.indexOfFirst { it >= seconds }

    /** The recording without the samples from [fromSeconds] to [toSeconds]: a loss of signal. */
    fun without(fromSeconds: Double, toSeconds: Double): SyntheticDrive {
        val keep = time.indices.filter { time[it] < fromSeconds || time[it] > toSeconds }
        fun cut(values: List<Double>) = keep.map { values[it] }.toMutableList()
        return SyntheticDrive(
            cut(time), cut(speed), cut(along), cut(across), cut(height), cut(brake), cut(throttle), holds, pulls,
        )
    }
}

private const val TrailSeconds = 1.2
private const val HoldSeconds = 2.5
private const val CruiseSeconds = 3.0

/**
 * [car] driven as [options] say, recorded with seeded noise: a cruise, then laps of [DriveOptions.turns],
 * each a pull at full throttle, straight braking at the limit, [TrailSeconds] of trail braking
 * along the envelope's edge ((ax/axmax)^p + (ay/aymax)^p = 1) and the corner held at its side limit.
 * The acceleration along is the speed's own: on a grade it holds gravity, as GNSS speed does.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod") // One driver's lap, phase after phase.
fun syntheticDrive(car: TrueCar, options: DriveOptions = DriveOptions()): SyntheticDrive {
    val drive = SyntheticDrive()
    val random = Random(options.seed)
    val dt = 1 / options.hz
    val g = StandardGravity
    var steps = 0L
    var v = options.turns.last().cornerKmh / 3.6
    var x = 0.0
    fun noise() = options.noiseG * sqrt(-2 * ln(1 - random.nextDouble())) * cos(2 * PI * random.nextDouble())

    /** One sample of the tyres giving [tyreAlong] and [tyreAcross] g. */
    fun step(tyreAlong: Double, tyreAcross: Double, pedal: Double, throttle: Double) {
        val shown = tyreAlong - options.sinGrade
        drive.time += steps * dt
        drive.speed += v
        drive.along += shown + noise()
        drive.across += tyreAcross + noise()
        drive.height += x * options.sinGrade
        drive.brake += pedal
        drive.throttle += throttle
        x += v * dt
        v += shown * g * dt
        steps++
    }
    fun phase(seconds: Double, each: (Double) -> Unit) {
        val count = (seconds * options.hz).toInt()
        for (k in 0 until count) each(k / count.toDouble())
    }
    // The speed the trail braking takes off, so the straight braking ends where the trail begins.
    val edge = 2 / car.blend
    val trailShare = (0 until 1000).sumOf { cos(PI / 2 * (it + 0.5) / 1000).pow(edge) } / 1000

    phase(CruiseSeconds) { step(0.0, 0.0, 0.0, 0.3) }
    for (lap in 0 until options.laps) {
        val use = options.use(lap)
        for (turn in options.turns) {
            val side = if (turn.left) car.leftG else -car.rightG
            drive.pulls += steps * dt
            while (v * 3.6 < turn.topKmh) step(use * car.driveG(v * 3.6), 0.0, 0.0, use)
            phase(options.coastSeconds) { step(-options.coastG, 0.0, 0.0, 0.0) }
            val trailLoss = use * car.brakeG * g * trailShare * TrailSeconds
            while (v > turn.cornerKmh / 3.6 + trailLoss) step(-use * car.brakeG, 0.0, 1.0, 0.0)
            phase(TrailSeconds) { share ->
                val angle = PI / 2 * share
                step(-use * car.brakeG * cos(angle).pow(edge), use * side * sin(angle).pow(edge), 1.0, 0.0)
            }
            val from = steps * dt
            phase(HoldSeconds) { step(0.0, use * side, 0.0, 0.2) }
            drive.holds += from to steps * dt
        }
    }
    phase(CruiseSeconds) { step(0.0, 0.0, 0.0, 0.3) }
    return drive
}
