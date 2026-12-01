package com.flappedear.betterdriver.analysis.sim

import com.flappedear.betterdriver.analysis.data.StandardGravity
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.pow

/** Metres per second in a km/h. */
internal const val MpsPerKmh = 1 / 3.6

/**
 * What the car can do at one speed, m/s²: slow down ([brake]), speed up ([drive], what is left of
 * the engine after drag, so it may be negative at a speed the car cannot hold), turn [left] and
 * [right]. Used together they trade off as [blend] says ([available]).
 */
class AxisLimits(val brake: Double, val drive: Double, val left: Double, val right: Double, val blend: Double) {
    /** The lateral limit towards a turn of [curvature] (positive left). */
    fun lateral(curvature: Double): Double = if (curvature >= 0) left else right

    /**
     * How much of [along] (a braking or driving limit) is left while the tyres give [lateral] m/s²
     * of a side limit of [limit]: (ax/axmax)^p + (ay/aymax)^p ≤ 1 with p = [blend]. 2 is the
     * friction ellipse, 1 a driver who never brakes and turns at once, infinity a car that does
     * both in full.
     */
    fun available(along: Double, lateral: Double, limit: Double): Double {
        if (along <= 0.0) return along
        val used = if (limit > 0.0) abs(lateral) / limit else 1.0
        return when {
            used >= 1.0 -> 0.0
            blend.isInfinite() -> along
            else -> along * (1 - used.pow(blend)).pow(1 / blend)
        }
    }
}

/** What the car can do at each speed (m/s), as the speed profile reads it. */
fun interface CarLimits {
    fun at(speedMps: Double): AxisLimits
}

/** Where a limit of the envelope comes from. */
@Serializable
enum class LimitBasis {
    /** The driver reached it in several separate manoeuvres. */
    Demonstrated,

    /** Not reached at this speed: taken from the nearest speed where it was, or from the car's kind. */
    Assumed,

    /** Nothing to go by: no advice may lean on it. */
    Unknown,
}

/**
 * One limit of the envelope in g: [g] reached in [manoeuvres] separate manoeuvres that agree to
 * within [spreadG] (a robust spread, as g). An [LimitBasis.Unknown] limit has no value to use.
 */
@Serializable
data class GgvLimit(
    val g: Double,
    val basis: LimitBasis = LimitBasis.Demonstrated,
    val manoeuvres: Int = 0,
    val spreadG: Double = 0.0,
) {
    init {
        require(g.isFinite() && spreadG.isFinite() && spreadG >= 0.0) { "a limit needs a finite value and spread" }
    }

    /** The limit less [spreads] of its spread: what to plan with. */
    fun cautious(spreads: Double): GgvLimit = copy(g = g - spreads * spreadG)
}

/** The car's four limits around [speedKmh]. [drive] is net of drag; the others are positive. */
@Serializable
data class GgvBand(
    val speedKmh: Double,
    val brake: GgvLimit,
    val drive: GgvLimit,
    val left: GgvLimit,
    val right: GgvLimit,
) {
    val limits: List<GgvLimit> get() = listOf(brake, drive, left, right)
}

/**
 * The G-G-V envelope (FBBD-509): the longitudinal and lateral accelerations the car reaches
 * together, by speed. [bands] in rising speed; between two bands the limits are read in a straight
 * line, outside them the nearest band's hold. [blend] is how braking or driving trades against
 * turning ([AxisLimits.available]); null for infinity, as JSON has no such number.
 */
@Serializable
data class GgvEnvelope(val bands: List<GgvBand>, val blend: Double? = EllipseBlend) : CarLimits {
    init {
        require(bands.isNotEmpty()) { "an envelope has at least one speed band" }
        require(bands.zipWithNext().all { (a, b) -> a.speedKmh < b.speedKmh }) { "speed bands rise" }
        require(blend == null || blend >= 1.0) { "a blend below 1 is no envelope: $blend" }
    }

    /** No limit is [LimitBasis.Unknown]: the envelope can be planned with. */
    val known: Boolean get() = bands.all { b -> b.limits.none { it.basis == LimitBasis.Unknown } }

    override fun at(speedMps: Double): AxisLimits {
        val kmh = speedMps / MpsPerKmh
        val above = bands.indexOfFirst { it.speedKmh >= kmh }
        val (a, b) = when (above) {
            -1 -> bands.last() to bands.last()
            0 -> bands.first() to bands.first()
            else -> bands[above - 1] to bands[above]
        }
        val share = if (a === b) 0.0 else (kmh - a.speedKmh) / (b.speedKmh - a.speedKmh)
        fun read(of: (GgvBand) -> GgvLimit) = (of(a).g + (of(b).g - of(a).g) * share) * StandardGravity
        return AxisLimits(
            read { it.brake }, read { it.drive }, read { it.left }, read { it.right },
            blend ?: Double.POSITIVE_INFINITY,
        )
    }

    /** Every limit less [spreads] of its own spread ([GgvLimit.cautious]). */
    fun cautious(spreads: Double): GgvEnvelope = copy(
        bands = bands.map { b ->
            b.copy(
                brake = b.brake.cautious(spreads), drive = b.drive.cautious(spreads),
                left = b.left.cautious(spreads), right = b.right.cautious(spreads),
            )
        },
    )

    companion object {
        /** The friction ellipse. */
        const val EllipseBlend = 2.0

        /** The same limits at every speed, in g: a car without drag or lift, for sums checked by hand. */
        fun flat(brakeG: Double, driveG: Double, lateralG: Double, blend: Double? = EllipseBlend): GgvEnvelope {
            val lateral = GgvLimit(lateralG)
            return GgvEnvelope(listOf(GgvBand(0.0, GgvLimit(brakeG), GgvLimit(driveG), lateral, lateral)), blend)
        }
    }
}
