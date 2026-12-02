package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.map.MinimumGgSpeedMetersPerSecond
import com.flappedear.betterdriver.analysis.sim.GgvEnvelope
import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import kotlin.math.abs
import kotlin.math.pow

// What the car can do, from what it did (FBBD-512). The model line (FBBD-509) simulates lines
// nobody has driven, with an envelope of what this car and this driver reach. Here that envelope
// is estimated from a recording: the samples that can be trusted, gravity taken out, cut into
// manoeuvres per axis ([manoeuvresOf]), pooled by speed band, and read as limits with their
// spread ([envelopeOf]). What was not seen is not made up: it is assumed from a neighbour and
// marked so, or left unknown.

/** A wait between two samples longer than this many usual steps is a loss of signal, as a channel's gap is. */
internal const val GapIntervals = 3.0

/**
 * Samples this close to a loss of signal, or to the recording's ends, are left out: a receiver that
 * finds its fix again settles over about a second, and smoothing reaches 0.6 s across the edge.
 */
const val GapGuardSeconds = 1.0

/**
 * Slowing at this or more is a braking manoeuvre: a lift slows a car by about 0.1 g (engine and
 * drag), and nothing gentler than twice that is near any limit.
 */
const val BrakeThresholdG = 0.2

/** Turning at this or more is a cornering manoeuvre: below it the car is following the road, not using the tyres. */
const val LateralThresholdG = 0.2

/**
 * Speeding up at this or more is a drive manoeuvre: under it the car is holding its speed, and the
 * noise of the acceleration is as large as the acceleration.
 */
const val DriveThresholdG = 0.05

/**
 * A sample counts for an axis only while the other axis is used less than this, in g: the level at
 * which that use would be a manoeuvre of its own. Trailing the brake into a corner the car is at
 * neither limit, and what it does with both belongs to the blend; counted for one axis it would
 * be a low "limit" in every band the trail passes through. On a friction ellipse 0.2 g across
 * leaves 98 % of 1 g along.
 */
const val PureAxisG = 0.2

/** An accelerator at this share or more is full throttle, as the driving states have it (90 %). */
const val FullThrottleShare = 0.9

/** A brake signal at this or more is the pedal applied ([CarSamples.brake] is 1 or 0). */
private const val BrakeApplied = 0.5

/**
 * Braking and turning are both substantial from this share of each one's limit: under it the
 * exponent that fits a point swings with a hundredth of a g, above it the tyre is asked for both.
 */
const val BlendShare = 0.4

/** A limit under this, in g, is too small to measure shares of. */
private const val MinBlendLimitG = 0.2

/** Bisection steps for the blend's exponent: 2⁻³⁰ of its range is far finer than it is quoted. */
private const val BlendSteps = 30

/** The longest wait between two of [samples] that is still continuous data. */
internal fun gapSecondsOf(stepSeconds: Double): Double =
    if (stepSeconds > 0.0) stepSeconds * GapIntervals else Double.POSITIVE_INFINITY

/**
 * The capability model of one recording (FBBD-512): [samples] driven in [conditions], from the
 * session [sessionId] that began at [startUtcMillis] and holds [laps] timed laps (null when not
 * cut into laps). Samples under [MinimumGgSpeedMetersPerSecond], without a reading or within
 * [GapGuardSeconds] of a loss of signal are left out. With a brake signal only braking with the
 * pedal applied counts, with a throttle signal only driving at full throttle; without them the
 * model says its limits come from slowing and speeding up as seen
 * ([CapabilityModel.brakeConfirmed]). The acceleration along the road has gravity taken out where a
 * height allows ([tyreLongitudinal]). A sample counts for one axis only while the other is nearly
 * idle ([PureAxisG]); braking and turning at once is what the blend is read from.
 */
fun estimateCapability(
    samples: CarSamples,
    conditions: Conditions,
    sessionId: String,
    startUtcMillis: Long,
    laps: Int? = null,
): CapabilityModel {
    val gap = gapSecondsOf(samples.stepSeconds)
    val usable = usableSamples(samples, gap)
    val along = tyreLongitudinal(samples, gap)
    val signals = AxisSignals(samples, usable, along.g)
    val manoeuvres = Axis.entries.associateWith { axis ->
        manoeuvresOf(signals.of(axis), thresholdOf(axis), steady = axis == Axis.Drive && samples.hasThrottle)
    }
    val pools = poolsOf(manoeuvres, startUtcMillis)
    // The blend is read against the limits just found, so they come first.
    val blend = blendManoeuvres(signals, envelopeOf(pools, AxisPool()))
    val seconds = if (samples.size > 1) samples.timeSeconds.last() - samples.timeSeconds.first() else 0.0
    return capabilityModelOf(
        conditions,
        pools,
        AxisPool.of(
            blend.map { PoolObservation(it.levels.values.max(), utcMillisOf(startUtcMillis, it.startSeconds)) },
        ),
        ModelFacts(
            listOf(CapabilitySource(sessionId, startUtcMillis, seconds, laps, usable.count { it })),
            AxisCounts(
                manoeuvres.getValue(Axis.Brake).size,
                manoeuvres.getValue(Axis.Drive).size,
                manoeuvres.getValue(Axis.Left).size,
                manoeuvres.getValue(Axis.Right).size,
            ),
            gradeCorrected = along.gradeCorrected,
            brakeConfirmed = samples.hasBrake,
            driveConfirmed = samples.hasThrottle,
        ),
    )
}

private fun thresholdOf(axis: Axis): Double = when (axis) {
    Axis.Brake -> BrakeThresholdG
    Axis.Drive -> DriveThresholdG
    Axis.Left, Axis.Right -> LateralThresholdG
}

/**
 * Which of [samples] can be trusted: a speed of [MinimumGgSpeedMetersPerSecond] or more (below it
 * the direction of travel is GPS noise) and no loss of signal ([gapSeconds]) or end of the
 * recording within [GapGuardSeconds].
 */
internal fun usableSamples(samples: CarSamples, gapSeconds: Double): BooleanArray {
    val t = samples.timeSeconds
    val n = samples.size
    val usable = BooleanArray(n) { samples.speedMps[it] >= MinimumGgSpeedMetersPerSecond }
    // The last edge behind each sample, then the next one ahead of it.
    var edge = if (n > 0) t[0] else 0.0
    for (i in 0 until n) {
        if (i > 0 && t[i] - t[i - 1] > gapSeconds) edge = t[i]
        if (t[i] - edge < GapGuardSeconds) usable[i] = false
    }
    edge = if (n > 0) t[n - 1] else 0.0
    for (i in n - 1 downTo 0) {
        if (i < n - 1 && t[i + 1] - t[i] > gapSeconds) edge = t[i]
        if (edge - t[i] < GapGuardSeconds) usable[i] = false
    }
    return usable
}

/** The four axes of [samples] as signals: [along] is the tyres' acceleration along the road, [usable] whom to trust. */
internal class AxisSignals(val samples: CarSamples, val usable: BooleanArray, val along: DoubleArray) {
    /** The signal of [value] where the sample can be trusted and the [other] axis is nearly idle ([PureAxisG]). */
    private fun signal(other: DoubleArray, value: (Int) -> Double) = AxisSignal(
        samples.timeSeconds,
        samples.speedMps,
        DoubleArray(samples.size) { if (usable[it] && abs(other[it]) < PureAxisG) value(it) else Double.NaN },
        samples.stepSeconds,
    )

    /** [values] as a signal on the samples' clock, as given. */
    fun signalOf(values: DoubleArray) = AxisSignal(samples.timeSeconds, samples.speedMps, values, samples.stepSeconds)

    fun of(axis: Axis): AxisSignal = when (axis) {
        // With a pedal, a sample off it (or with the pedal not known) is no braking: NaN fails the comparison.
        Axis.Brake -> {
            val pedal = samples.brake?.takeIf { samples.hasBrake }
            signal(samples.lateralG) { if (pedal == null || pedal[it] >= BrakeApplied) -along[it] else Double.NaN }
        }
        Axis.Drive -> {
            val throttle = samples.throttle?.takeIf { samples.hasThrottle }
            val full = { i: Int -> throttle == null || throttle[i] >= FullThrottleShare }
            signal(samples.lateralG) { if (full(it)) along[it] else Double.NaN }
        }
        Axis.Left -> signal(along) { samples.lateralG[it] }
        Axis.Right -> signal(along) { -samples.lateralG[it] }
    }
}

/**
 * The manoeuvres in which braking and turning were both substantial ([BlendShare] of each limit
 * of [limits]), each with the highest exponent it held ([blendExponent]) as its level. Driving and
 * turning is left out on purpose: where the engine is the limit, full throttle through a corner
 * says nothing of the tyres, and would read as a car that does both in full.
 */
private fun blendManoeuvres(signals: AxisSignals, limits: GgvEnvelope): List<Manoeuvre> {
    val samples = signals.samples
    val exponent = DoubleArray(samples.size) { i ->
        if (!signals.usable[i]) return@DoubleArray Double.NaN
        val lateral = samples.lateralG[i]
        val band = limits.nearestBand(samples.speedMps[i])
        val braking = -signals.along[i] / shareable(band.brake)
        val turning = abs(lateral) / shareable(if (lateral >= 0) band.left else band.right)
        if (braking >= BlendShare && turning >= BlendShare) blendExponent(braking, turning) else Double.NaN
    }
    return manoeuvresOf(signals.signalOf(exponent), UndemonstratedBlend, steady = false)
}

/** A limit to take shares of, in g; NaN when it is unknown or too small, which no share then passes. */
private fun shareable(limit: GgvLimit): Double =
    if (limit.basis != LimitBasis.Unknown && limit.g >= MinBlendLimitG) limit.g else Double.NaN

/**
 * The exponent p that puts a point using the shares [u] and [w] of two limits on the envelope,
 * u^p + w^p = 1 (AxisLimits.available), between [UndemonstratedBlend] and [MaxBlend]: 1 for a point
 * inside the straight line between the limits, 2 on the friction ellipse.
 */
internal fun blendExponent(u: Double, w: Double): Double {
    fun over(p: Double) = u.pow(p) + w.pow(p) - 1
    var low = UndemonstratedBlend
    var high = MaxBlend
    if (over(low) <= 0.0) high = low
    if (u >= 1.0 || w >= 1.0 || over(high) >= 0.0) low = high
    repeat(BlendSteps) {
        val middle = (low + high) / 2
        if (over(middle) > 0.0) low = middle else high = middle
    }
    return (low + high) / 2
}
