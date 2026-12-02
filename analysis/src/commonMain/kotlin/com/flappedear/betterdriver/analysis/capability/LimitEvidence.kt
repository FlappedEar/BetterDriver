package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.sim.GgvBand
import com.flappedear.betterdriver.analysis.sim.GgvEnvelope
import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import kotlinx.serialization.Serializable

// Is a limit the car's, or only the most the driver has asked of it so far? (FBBD-512) A calm first
// lap gives an envelope too: low limits, each reached twice. The numbers alone cannot tell it from a
// car on wet tyres, so the model says how the limit was met. A car's limit is a ceiling: the driver
// comes up against it again and again, lap after lap, and it stays where it is. So an axis has a
// plateau when at least [PlateauManoeuvres] separate manoeuvres came within [NearLimitShare] of
// their band's limit, the first and the last of them at least [PlateauSpanSeconds] apart (more than
// a lap of most circuits, so one lap cannot show it), and at least two of them fall in the first
// half of the time the axis was driven at all. With enough of them but all in the later half the
// driver is still building up: the limit is still rising. Anything less is too few to say, and so
// are fewer than [PlateauLaps] timed laps in all when the sessions were cut into laps: a long lap
// lasts minutes, and coming back to a corner is what shows its ceiling.
//
// What this cannot see: a driver who holds the same seven tenths lap after lap shows a plateau
// too. The indicator rules out the first laps and a driver still speeding up, no more.
//
// But for the brakes, where the tyres themselves say more. The four tyres that hold the car in a
// corner are the four that stop it, so a road car brakes at least as hard as it corners. A brake
// plateau under [BrakeGripShare] of the side grip the same model demonstrates is the driver's
// habit, not the car's limit: under the grip. (On Arek's FR-S days the corners show 0.9 to 1.0 g
// and the braking 0.65 to 0.8 g, lap after lap.)

/** A manoeuvre at this share of its band's limit or more came up against it. */
const val NearLimitShare = 0.9

/** A ceiling shows in at least this many separate manoeuvres: two set the limit, two more return to it. */
const val PlateauManoeuvres = 4

/** The manoeuvres at the limit span at least this long: three minutes is more than a lap of most circuits. */
const val PlateauSpanSeconds = 180.0

/**
 * Braking that plateaus under this share of the demonstrated side grip is not the tyres' limit: a
 * road car stops at 1 g or more on tyres that corner at 1 g, and 15 % is past the spread of both.
 */
const val BrakeGripShare = 0.85

/** With laps counted, a ceiling needs this many: one to find a level, two to come back to it. */
const val PlateauLaps = 3

private const val MillisPerSecond = 1000.0

/** How an axis's limit was met ([limitEvidence]). */
@Serializable
enum class LimitEvidence {
    /** The driver came up against the same level again and again over time: taken as the car's limit. */
    Plateau,

    /** The levels near the limit all come late: the driver is still building up, the limit was not found. */
    Rising,

    /** Too few manoeuvres near the limit, or all within one lap: the limit was not found. */
    TooFew,

    /** Braking only: a plateau, but well under the grip the corners showed. The tyres have more ([BrakeGripShare]). */
    UnderGrip,
}

/** [LimitEvidence] of each axis. */
@Serializable
data class AxisEvidence(
    val brake: LimitEvidence = LimitEvidence.TooFew,
    val drive: LimitEvidence = LimitEvidence.TooFew,
    val left: LimitEvidence = LimitEvidence.TooFew,
    val right: LimitEvidence = LimitEvidence.TooFew,
) {
    fun of(axis: Axis): LimitEvidence = when (axis) {
        Axis.Brake -> brake
        Axis.Drive -> drive
        Axis.Left -> left
        Axis.Right -> right
    }
}

/** The limit of [axis] in this band. */
fun GgvBand.limit(axis: Axis): GgvLimit = when (axis) {
    Axis.Brake -> brake
    Axis.Drive -> drive
    Axis.Left -> left
    Axis.Right -> right
}

/**
 * How each axis of [envelope] met its limits, from the [pools] it was made from and the [sources]
 * they were driven in.
 */
internal fun axisEvidence(pools: List<BandPool>, envelope: GgvEnvelope, sources: List<CapabilitySource>): AxisEvidence {
    // Laps count only when every session tells them: a road drive has none, and is judged by time alone.
    val laps = sources.map { it.laps }.takeIf { all -> all.none { it == null } }?.sumOf { it ?: 0 }
    val lapped = laps == null || laps >= PlateauLaps
    fun of(axis: Axis) = if (lapped) limitEvidence(axis, pools, envelope) else LimitEvidence.TooFew
    val grip = listOfNotNull(envelope.highest(Axis.Left), envelope.highest(Axis.Right)).maxOfOrNull { it.g }
    val braking = envelope.highest(Axis.Brake)?.g
    val under = grip != null && braking != null && braking < grip * BrakeGripShare
    val brake = of(Axis.Brake).let { if (it == LimitEvidence.Plateau && under) LimitEvidence.UnderGrip else it }
    return AxisEvidence(brake, of(Axis.Drive), of(Axis.Left), of(Axis.Right))
}

/** How [axis] met its limits: the rule at the top of this file. */
private fun limitEvidence(axis: Axis, pools: List<BandPool>, envelope: GgvEnvelope): LimitEvidence {
    val driven = pools.map { it.of(axis) }.filter { it.count > 0 }
    // A manoeuvre through several bands is one manoeuvre: counted by when it began.
    val near = pools.flatMap { pool ->
        val limit = envelope.bands.firstOrNull { it.speedKmh == bandSpeedKmh(pool.band) }?.limit(axis)
        if (limit?.basis != LimitBasis.Demonstrated) {
            emptyList()
        } else {
            pool.of(axis).top.filter { it.value >= limit.g * NearLimitShare }.map { it.atUtcMillis }
        }
    }.distinct().sorted()
    val enough = near.size >= PlateauManoeuvres &&
        (near.last() - near.first()) / MillisPerSecond >= PlateauSpanSeconds
    return if (!enough) {
        LimitEvidence.TooFew
    } else {
        val middle = (driven.minOf { it.firstUtcMillis } + driven.maxOf { it.lastUtcMillis }) / 2
        if (near.count { it <= middle } >= 2) LimitEvidence.Plateau else LimitEvidence.Rising
    }
}
