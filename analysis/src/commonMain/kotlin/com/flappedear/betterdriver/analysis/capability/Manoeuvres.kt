package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.sim.MpsPerKmh
import kotlin.math.ceil
import kotlin.math.floor

// Manoeuvres, not samples (FBBD-512). A limit is something the driver did, held and did again: a
// braking, a corner, a pull out of one. So the samples of each axis are cut into manoeuvres, each
// manoeuvre gives one sustained level per speed band it passes through, and the envelope counts
// manoeuvres. A kerb strike or a jolt lasts a sample or two and moves no level.

/** The four ways the car uses its tyres, each with its own limit by speed. */
enum class Axis { Brake, Drive, Left, Right }

/**
 * The envelope's speed bands are this wide: narrow enough for the drive, which falls with speed by
 * a few hundredths of g over 20 km/h, wide enough that a session's corners fill a band twice.
 */
const val BandWidthKmh = 20.0

/**
 * A manoeuvre's level is read over this long: longer than twice a kerb strike or a jolt through
 * the body (0.1 to 0.2 s), so one cannot carry it, and shorter than the shortest limit phase worth
 * the name, the half second of a chicane's first turn.
 */
const val SustainSeconds = 0.4

/**
 * The level of a window is the one the car stayed above for this share of it. The best window of a
 * manoeuvre is picked for being high, noise and all: its median would read about 0.02 g over a
 * steady 1 g seen through 0.03 g of noise, its lower quartile reads level, and on a quieter signal
 * a few thousandths under. A limit that errs is to err low.
 */
const val SustainShare = 0.75

/** A stretch above the threshold shorter than this is no manoeuvre: a twitch of the wheel or a dab of brake. */
const val MinManoeuvreSeconds = 0.5

/**
 * Two stretches this close are one manoeuvre: a gear change or a correction interrupts for under
 * a second and the turns of a chicane follow within two, on one approach and one patch of road.
 * Only stretches further apart are separate proof.
 */
const val IndependenceSeconds = 3.0

/** A level is kept to this many decimals of a g: finer than any sensor here, and stable in a file. */
internal const val LevelDecimals = 4

/** Seconds: two times this close are the same time, whatever the rounding of a 10 or 25 Hz clock. */
private const val TimeTolerance = 1e-6

/** One manoeuvre: when it began (the samples' clock) and its sustained level in each speed band it passed through. */
internal class Manoeuvre(val startSeconds: Double, val levels: Map<Int, Double>)

/** The speed band of [speedMps]: band n runs from n to n + 1 times [BandWidthKmh]. */
internal fun bandOf(speedMps: Double): Int = floor(speedMps / MpsPerKmh / BandWidthKmh).toInt()

/** The speed a band's limits are quoted at, km/h: its middle. */
internal fun bandSpeedKmh(band: Int): Double = (band + 1.0 / 2) * BandWidthKmh

/** One axis of a recording as the manoeuvres are cut from it. */
internal class AxisSignal(
    val timeSeconds: DoubleArray,
    val speedMps: DoubleArray,
    /** The acceleration towards the axis in g; NaN where the sample does not count for it. */
    val value: DoubleArray,
    /** The usual time between two samples. */
    val stepSeconds: Double,
) {
    /** A wait between two samples longer than this is a loss of signal, never bridged. */
    val gapSeconds: Double get() = gapSecondsOf(stepSeconds)
}

/**
 * The manoeuvres of [signal]: stretches of samples at or above [threshold] without a break that
 * last [MinManoeuvreSeconds], those closer than [IndependenceSeconds] taken as one. The level in a
 * speed band is the best one held over [SustainSeconds] there ([SustainShare]), or with [steady] the median of all the
 * manoeuvre's samples in the band, for a quantity that is held and not peaked (full throttle).
 */
internal fun manoeuvresOf(signal: AxisSignal, threshold: Double, steady: Boolean): List<Manoeuvre> {
    val t = signal.timeSeconds
    val groups = mutableListOf<MutableList<IntRange>>()
    for (stretch in stretchesOf(signal, threshold)) {
        val last = groups.lastOrNull()
        if (last != null && t[stretch.first] - t[last.last().last] < IndependenceSeconds) {
            last += stretch
        } else {
            groups += mutableListOf(stretch)
        }
    }
    return groups.mapNotNull { group ->
        val levels = if (steady) steadyLevels(signal, group) else peakLevels(signal, group)
        if (levels.isEmpty()) null else Manoeuvre(t[group.first().first], levels)
    }
}

/** The unbroken stretches of [signal] at or above [threshold] lasting [MinManoeuvreSeconds]. */
private fun stretchesOf(signal: AxisSignal, threshold: Double): List<IntRange> {
    val t = signal.timeSeconds
    val found = mutableListOf<IntRange>()
    var from = -1
    for (i in 0..t.size) {
        val above = i < t.size && signal.value[i] >= threshold
        val joined = above && from >= 0 && t[i] - t[i - 1] <= signal.gapSeconds
        if (from >= 0 && !joined) {
            if (t[i - 1] - t[from] >= MinManoeuvreSeconds - TimeTolerance) found += from until i
            from = -1
        }
        if (above && from < 0) from = i
    }
    return found
}

/** The best level held over [SustainSeconds] of [stretches] in each speed band, by the window's mean speed. */
private fun peakLevels(signal: AxisSignal, stretches: List<IntRange>): Map<Int, Double> {
    val t = signal.timeSeconds
    val best = HashMap<Int, Double>()
    for (stretch in stretches) {
        var end = stretch.first
        for (start in stretch) {
            while (end < stretch.last && t[end] - t[start] < SustainSeconds - TimeTolerance) end++
            if (t[end] - t[start] < SustainSeconds - TimeTolerance) break
            val band = bandOf(mean(signal.speedMps, start, end))
            val level = sustained(signal.value.copyOfRange(start, end + 1))
            if (level > (best[band] ?: Double.NEGATIVE_INFINITY)) best[band] = level
        }
    }
    return best.mapValues { roundTo(it.value, LevelDecimals) }
}

/** The median of all samples of [stretches] in each speed band they spend [SustainSeconds] in. */
private fun steadyLevels(signal: AxisSignal, stretches: List<IntRange>): Map<Int, Double> {
    val step = signal.stepSeconds
    val needed = if (step > 0.0) ceil(SustainSeconds / step - TimeTolerance).toInt() else 1
    val byBand = HashMap<Int, MutableList<Double>>()
    for (stretch in stretches) {
        for (i in stretch) byBand.getOrPut(bandOf(signal.speedMps[i])) { mutableListOf() } += signal.value[i]
    }
    return byBand.filterValues { it.size >= needed }
        .mapValues { roundTo(median(it.value.toDoubleArray()), LevelDecimals) }
}

private fun mean(values: DoubleArray, from: Int, to: Int): Double {
    var sum = 0.0
    for (i in from..to) sum += values[i]
    return sum / (to - from + 1)
}

/** The level [values] stay at or above for [SustainShare] of them; sorts them in place. */
private fun sustained(values: DoubleArray): Double {
    values.sort()
    return values[((values.size - 1) * (1 - SustainShare)).toInt()]
}

/** The median of [values] (the mean of the middle two of an even count); sorts them in place. */
internal fun median(values: DoubleArray): Double {
    values.sort()
    val middle = values.size / 2
    return if (values.size % 2 == 1) values[middle] else (values[middle - 1] + values[middle]) / 2
}

/** [value] to [decimals] places. */
internal fun roundTo(value: Double, decimals: Int): Double {
    var scale = 1.0
    repeat(decimals) { scale *= Ten }
    return kotlin.math.round(value * scale) / scale
}

private const val Ten = 10.0
