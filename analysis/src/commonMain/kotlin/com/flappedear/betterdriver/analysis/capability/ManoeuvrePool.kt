package com.flappedear.betterdriver.analysis.capability

import kotlinx.serialization.Serializable

// The manoeuvre pools (FBBD-512): what a capability model keeps of the manoeuvres it was built
// from, so that the next session's can be added and the limits worked out again from all of them.
// A limit is read near the top of a pool, so only the top is kept, with the count of all.

/**
 * A pool keeps this many of its highest manoeuvres: the limit is found among the upper half of
 * them ([MaxLimitRank]) and its spread is read from as many again around it. Enough for a band and
 * axis driven 640 times, about a season of track days; past that the limit creeps a little higher
 * in the pool than a twentieth.
 */
const val KeptManoeuvres = 64

/** One manoeuvre's level (g; for the blend, its exponent) and when the manoeuvre began. */
@Serializable
data class PoolObservation(val value: Double, val atUtcMillis: Long)

/**
 * The manoeuvres of one axis in one speed band: how many there were ([count]), the highest
 * [KeptManoeuvres] of them ([top], highest first), and when the first and the last began.
 */
@Serializable
data class AxisPool(
    val count: Int = 0,
    val top: List<PoolObservation> = emptyList(),
    val firstUtcMillis: Long = 0,
    val lastUtcMillis: Long = 0,
) {
    /** Both pools' manoeuvres as one: the counts add, the highest of either are kept. */
    operator fun plus(other: AxisPool): AxisPool = when {
        count == 0 -> other
        other.count == 0 -> this
        else -> AxisPool(
            count + other.count,
            kept(top + other.top),
            minOf(firstUtcMillis, other.firstUtcMillis),
            maxOf(lastUtcMillis, other.lastUtcMillis),
        )
    }

    companion object {
        /** The pool of [observations], each one manoeuvre. */
        fun of(observations: List<PoolObservation>): AxisPool = if (observations.isEmpty()) {
            AxisPool()
        } else {
            AxisPool(
                observations.size,
                kept(observations),
                observations.minOf { it.atUtcMillis },
                observations.maxOf { it.atUtcMillis },
            )
        }

        /** Highest first, the earlier first of two alike, so the same manoeuvres always give the same list. */
        private fun kept(observations: List<PoolObservation>): List<PoolObservation> = observations
            .sortedWith(compareByDescending<PoolObservation> { it.value }.thenBy { it.atUtcMillis })
            .take(KeptManoeuvres)
    }
}

/** The four axes' pools of speed band [band] ([bandOf]). */
@Serializable
data class BandPool(
    val band: Int,
    val brake: AxisPool = AxisPool(),
    val drive: AxisPool = AxisPool(),
    val left: AxisPool = AxisPool(),
    val right: AxisPool = AxisPool(),
) {
    fun of(axis: Axis): AxisPool = when (axis) {
        Axis.Brake -> brake
        Axis.Drive -> drive
        Axis.Left -> left
        Axis.Right -> right
    }

    operator fun plus(other: BandPool): BandPool =
        BandPool(band, brake + other.brake, drive + other.drive, left + other.left, right + other.right)
}

/** The pools of [a] and [b] together, band by band, in rising speed. */
internal fun mergedPools(a: List<BandPool>, b: List<BandPool>): List<BandPool> =
    (a + b).groupBy { it.band }.map { (_, pools) -> pools.reduce(BandPool::plus) }.sortedBy { it.band }

/**
 * The band pools of one recording's manoeuvres, each axis's list as [manoeuvresOf] found it, with
 * the recording's clock starting at [startUtcMillis].
 */
internal fun poolsOf(manoeuvres: Map<Axis, List<Manoeuvre>>, startUtcMillis: Long): List<BandPool> {
    fun pool(axis: Axis, band: Int) = AxisPool.of(
        manoeuvres[axis].orEmpty().mapNotNull { m ->
            m.levels[band]?.let { PoolObservation(it, utcMillisOf(startUtcMillis, m.startSeconds)) }
        },
    )
    return manoeuvres.values.flatten().flatMap { it.levels.keys }.distinct().sorted().map { band ->
        BandPool(band, pool(Axis.Brake, band), pool(Axis.Drive, band), pool(Axis.Left, band), pool(Axis.Right, band))
    }
}

private const val MillisPerSecond = 1000.0

/** The moment [seconds] after [startUtcMillis]. */
internal fun utcMillisOf(startUtcMillis: Long, seconds: Double): Long =
    startUtcMillis + kotlin.math.round(seconds * MillisPerSecond).toLong()
