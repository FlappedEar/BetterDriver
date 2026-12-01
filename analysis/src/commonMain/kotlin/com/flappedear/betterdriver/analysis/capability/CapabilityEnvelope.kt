package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.sim.GgvBand
import com.flappedear.betterdriver.analysis.sim.GgvEnvelope
import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

// The envelope from the manoeuvre pools (FBBD-512). In each speed band and axis the limit is a
// level the driver reached more than once: the second highest manoeuvre, as everywhere in the
// app a value counts once it was driven twice (FBBD-177), and with many manoeuvres the one that a
// twentieth of them reach, so two freak ones among hundreds do not set it. A band without two
// manoeuvres takes its limit from the nearest band that has them and says so (Assumed); an axis
// never seen at all stays Unknown. The drive is what is left of the engine after drag and falls
// with speed, so it is only ever taken from a faster band, never from a slower one.

/** The limit is the manoeuvre this share of them reach or beat, and never higher than the second. */
const val LimitTopShare = 0.05

/** The limit is at most this far down the pool: half of what a pool keeps, so its spread has both sides. */
const val MaxLimitRank = KeptManoeuvres / 2

/**
 * No limit is quoted finer than this, in g: what an acceleration from GNSS speed or from an
 * accelerometer in a moving car repeats to once smoothed, however well a few manoeuvres happen to
 * agree.
 */
const val MeasurementSpreadG = 0.03

/**
 * A limit taken from a neighbouring band is this much less sure for every band of distance: grip
 * changes with speed through load, tyre temperature and what little lift a road car has, a few
 * hundredths of g over 20 km/h.
 */
const val AssumedSpreadPerBandG = 0.03

/**
 * The spread of a limit seen in one manoeuvre only: a peak repeats to about 0.1 g from lap to
 * lap (BeyondBest's BrakeRoomG reasoning, FBBD-312), and one manoeuvre has nothing to agree with.
 */
const val OnceSeenSpreadG = 0.1

/** A limit and its spread are quoted to a thousandth of a g. */
private const val LimitDecimals = 3

/** The blend is quoted to a hundredth. */
private const val BlendDecimals = 2

/** Scales a median absolute deviation to a standard deviation of normally spread values. */
private const val MadToSigma = 1.4826

/**
 * How braking combines with turning when nobody was seen doing both at once: not at all. A driver
 * who has never trailed the brake into a corner is not assumed to be able to (FBBD-512).
 */
const val UndemonstratedBlend = 1.0

/**
 * The highest blend the model states. At 4 a tyre at 84 % of its braking and 84 % of its side grip
 * at once is on the limit: closer to both limits than that is inside their own spread, and tells a
 * square envelope from a rounded one no more.
 */
const val MaxBlend = 4.0

/** An envelope that says nothing: one band, every limit [LimitBasis.Unknown], no blend shown. */
fun unknownEnvelope(): GgvEnvelope {
    val unknown = GgvLimit(0.0, LimitBasis.Unknown)
    return GgvEnvelope(listOf(GgvBand(0.0, unknown, unknown, unknown, unknown)), UndemonstratedBlend)
}

/**
 * The envelope of the manoeuvres in [pools], with the blend of [blend] (a pool of exponents,
 * [blendManoeuvres]): one band per [BandWidthKmh] from the slowest to the fastest band with a
 * manoeuvre, quoted at the band's middle. Without any, [unknownEnvelope].
 */
internal fun envelopeOf(pools: List<BandPool>, blend: AxisPool): GgvEnvelope {
    if (pools.isEmpty()) return unknownEnvelope()
    val byBand = pools.associateBy { it.band }
    val bands = (pools.minOf { it.band }..pools.maxOf { it.band }).toList()
    val limits = Axis.entries.associateWith { axis ->
        filled(axis, bands.map { byBand[it]?.of(axis) ?: AxisPool() })
    }
    return GgvEnvelope(
        bands.mapIndexed { i, band ->
            GgvBand(
                bandSpeedKmh(band),
                limits.getValue(Axis.Brake)[i],
                limits.getValue(Axis.Drive)[i],
                limits.getValue(Axis.Left)[i],
                limits.getValue(Axis.Right)[i],
            )
        },
        blendOf(blend),
    )
}

/** The blend [pool] shows: the exponent reached more than once, or [UndemonstratedBlend] without two manoeuvres. */
internal fun blendOf(pool: AxisPool): Double =
    if (pool.count < 2) {
        UndemonstratedBlend
    } else {
        roundTo(pool.top[limitRank(pool) - 1].value.coerceIn(UndemonstratedBlend, MaxBlend), BlendDecimals)
    }

/** Which of a pool's manoeuvres, counted from the highest, is the limit: the second, or [LimitTopShare] down. */
private fun limitRank(pool: AxisPool): Int =
    ceil(pool.count * LimitTopShare).toInt().coerceIn(2, maxOf(2, minOf(MaxLimitRank, pool.top.size / 2)))

/** The limit of [axis] in every band, from each band's [pools]: its own, else a neighbour's, else unknown. */
private fun filled(axis: Axis, pools: List<AxisPool>): List<GgvLimit> {
    val shown = pools.map { demonstrated(axis, it) }
    val once = pools.map { pool ->
        pool.takeIf { it.count == 1 }?.let { GgvLimit(it.top.first().value, LimitBasis.Assumed, 1, OnceSeenSpreadG) }
    }
    return pools.indices.map { i ->
        shown[i]
            ?: borrowed(axis, shown, i, pools[i].count)
            ?: once[i]
            ?: borrowed(axis, once, i, 0)
            ?: GgvLimit(0.0, LimitBasis.Unknown)
    }
}

/** The limit [pool] shows by itself: with two manoeuvres or more, the one at [limitRank] and how the top agrees. */
private fun demonstrated(axis: Axis, pool: AxisPool): GgvLimit? {
    if (pool.count < 2 || pool.top.size < 2) return null
    val rank = limitRank(pool)
    val around = pool.top.take(2 * rank + 1).map { it.value }
    val agreement = maxOf(robustSpread(around), MeasurementSpreadG)
    // Banking cannot be measured and is in every lateral level: independent of the scatter, so added in squares.
    val spread = if (axis == Axis.Left || axis == Axis.Right) hypot(agreement, BankingSpreadG) else agreement
    return GgvLimit(
        roundTo(pool.top[rank - 1].value, LimitDecimals),
        LimitBasis.Demonstrated,
        pool.count,
        roundTo(spread, LimitDecimals),
    )
}

/** How far [values] lie apart: the scaled median distance from their median, or the gap between two. */
private fun robustSpread(values: List<Double>): Double {
    if (values.size <= 2) return values.max() - values.min()
    val middle = median(values.toDoubleArray())
    return MadToSigma * median(DoubleArray(values.size) { abs(values[it] - middle) })
}

/**
 * The limit of band [i] taken from the nearest band that has one in [from] (the lower of two as
 * near), less sure by [AssumedSpreadPerBandG] a band; the drive from faster bands only. The band's
 * own [count] of manoeuvres stays with it. Null when no band can lend one.
 */
private fun borrowed(axis: Axis, from: List<GgvLimit?>, i: Int, count: Int): GgvLimit? {
    val lender = from.indices
        .filter { from[it] != null && it != i && (axis != Axis.Drive || it > i) }
        .minWithOrNull(compareBy<Int> { abs(it - i) }.thenBy { from[it]!!.g })
    return lender?.let {
        val limit = from[it]!!
        val spread = limit.spreadG + AssumedSpreadPerBandG * abs(it - i)
        GgvLimit(limit.g, LimitBasis.Assumed, count, roundTo(spread, LimitDecimals))
    }
}
