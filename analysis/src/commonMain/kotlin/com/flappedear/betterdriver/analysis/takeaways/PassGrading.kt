package com.flappedear.betterdriver.analysis.takeaways

import com.flappedear.betterdriver.analysis.corners.CornerPass
import com.flappedear.betterdriver.analysis.data.normalizedSpeedUnit
import kotlin.math.abs
import kotlin.math.max

private const val StoppedKmh = 15.0
private const val SlowHairpinKmh = 10.0
private const val SimilarMinimumKmh = 3.0
private const val KmhPerMph = 1.609344
private const val KmhPerMetrePerSecond = 3.6

internal class GradedPasses(
    val unit: String,
    val passes: List<TakeawayPass>,
    val clean: List<TakeawayPass>,
    val best: TakeawayPass,
)

/** Only comparable, moving passes can set the time against which slower passes are graded. */
internal fun gradePasses(passes: List<CornerPass>): GradedPasses? {
    val timed = passes.filter { it.comparable() }.sortedBy { it.lapIndex }
    val measured = timed.filter { it.minimumSpeed != null }
    val unit = measured.firstOrNull { kmhPer(it.speedUnit) != null }?.speedUnit
        ?: measured.firstOrNull()?.speedUnit.orEmpty()
    val stopped = apparentStops(timed)
    val bestSeconds = timed.filterNot { it in stopped }.minOfOrNull { it.seconds!! } ?: return null
    val graded = timed.map { p ->
        val s = p.seconds!!
        val loss = (s - bestSeconds).coerceAtLeast(0.0)
        val incident = p in stopped || loss >= incidentThreshold(bestSeconds)
        TakeawayPass(
            lapIndex = p.lapIndex,
            lapNumber = p.lapNumber,
            entryTime = p.entryTime,
            exitTime = p.exitTime,
            seconds = s,
            minimumSpeed = p.speedIn(unit),
            brakingMeters = p.brakingBeforeEntryMeters,
            brakingInferred = p.brakingInferred,
            lossSeconds = loss,
            incident = incident,
            problem = incident || loss >= max(ProblemLossSeconds, ProblemLossShare * bestSeconds),
        )
    }
    // The earliest of equally fast passes is the best: the one the driver found first.
    val clean = graded.filter { !it.incident }
    val best = clean.first { it.seconds == bestSeconds }
    return GradedPasses(unit, graded, clean, best)
}

private fun CornerPass.comparable(): Boolean =
    seconds != null && seconds.isFinite() && seconds > 0.0 &&
        (minimumSpeed == null || (minimumSpeed.isFinite() && minimumSpeed >= 0.0))

// Raw speeds with the same unit remain comparable even when the stop threshold cannot be applied.
private fun CornerPass.speedIn(unit: String): Double? =
    if (speedUnit == unit) minimumSpeed else kmhPer(unit)?.let { minKmh()?.div(it) }

private fun CornerPass.minKmh(): Double? = kmhPer(speedUnit)?.let { factor -> minimumSpeed?.times(factor) }

// A near-stop in an otherwise quick bend is suspect. A tight hairpin can routinely be taken below
// 15 km/h. Require corroboration by the other moving passes and never excuse an actual stop.
private fun apparentStops(timed: List<CornerPass>): Set<CornerPass> {
    val moving = timed.filter { (it.minKmh() ?: 0.0) >= SlowHairpinKmh }
    val usual = moving.takeIf { it.size >= MinimumCleanPasses }?.let { median(it.map { p -> p.minKmh()!! }) }
    return timed.filterTo(mutableSetOf()) { pass ->
        val speed = pass.minKmh() ?: return@filterTo false
        speed < StoppedKmh && (speed < SlowHairpinKmh || usual == null || speed < usual - SimilarMinimumKmh ||
            moving.none { other -> pass.similarTo(other) })
    }
}

private fun CornerPass.similarTo(other: CornerPass): Boolean =
    lapIndex != other.lapIndex && abs(minKmh()!! - other.minKmh()!!) <= SimilarMinimumKmh &&
        abs(seconds!! - other.seconds!!) < incidentThreshold(minOf(seconds, other.seconds))

private fun incidentThreshold(seconds: Double) = max(IncidentLossSeconds, IncidentLossShare * seconds)

/** Km/h per one [unit] of speed; null for a unit not known. */
private fun kmhPer(unit: String): Double? = when (normalizedSpeedUnit(unit)) {
    "km/h" -> 1.0
    "mph" -> KmhPerMph
    else -> if (unit.trim().lowercase() == "m/s") KmhPerMetrePerSecond else null
}
