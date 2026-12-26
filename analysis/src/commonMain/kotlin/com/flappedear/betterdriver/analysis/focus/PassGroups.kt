package com.flappedear.betterdriver.analysis.focus

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.confidence.ConsistentLaps
import com.flappedear.betterdriver.analysis.confidence.MinimumSupportingLaps
import com.flappedear.betterdriver.analysis.confidence.segmentSeconds
import com.flappedear.betterdriver.analysis.confidence.usableLaps
import com.flappedear.betterdriver.analysis.driving.cornerCoasting
import kotlin.math.max

// The passes through a next-session focus corner (FBBD-20): the faster ones against the others, and
// how they differ, each difference graded by the passes it rests on (FBBD-177).

/** The usable laps through a corner, by lap index: the fastest third (two at least) and the others. */
internal class PassGroups(val faster: List<Int>, val other: List<Int>)

internal fun passGroups(analysis: SessionAnalysis, segmentId: String): PassGroups? {
    val timed = analysis.usableLaps(segmentId)
        .mapNotNull { i -> analysis.segmentSeconds(segmentId, i)?.takeIf { it.isFinite() }?.let { i to it } }
        .sortedBy { it.second }
    val k = max(MinimumSupportingLaps, timed.size / FastShareDivisor)
    // Three laps at least, so there is one other pass besides the faster ones.
    return if (timed.size < ConsistentLaps || timed.size <= k) {
        null
    } else {
        PassGroups(timed.take(k).map { it.first }, timed.drop(k).map { it.first })
    }
}

private const val FastShareDivisor = 3

/**
 * How the faster passes through [segmentId] differ from the others, where the difference is worth a
 * change ([comparePasses], FBBD-540): the thresholds scale with the time the faster passes gain there.
 * Each change may carry its number ([FocusChange.precise]) only when every input to it is (FBBD-174,
 * FBBD-177): its channel measured (not speeds calculated from positions, not a braking point inferred
 * from the speed or read from a brake channel of unknown or calculated origin), its unit known, and
 * every pass it uses graded High there.
 */
internal fun cornerChanges(analysis: SessionAnalysis, segmentId: String, groups: PassGroups): List<FocusChange> =
    cornerComparison(analysis, segmentId, groups).changes

/** [cornerChanges] with why there is none and what was compared. */
internal fun cornerComparison(analysis: SessionAnalysis, segmentId: String, groups: PassGroups): PassComparison {
    fun passes(laps: List<Int>) = laps.mapNotNull { analysis.passValues(segmentId, it) }
    val faster = passes(groups.faster)
    val other = passes(groups.other)
    val gain = gainOf(faster, other)
    return comparePasses(faster, other, gain, analysis.passProvenance())
}

/** The median time of [other] passes less that of [faster] ones; null without times on both. */
internal fun gainOf(faster: List<PassValues>, other: List<PassValues>): Double? {
    val f = faster.mapNotNull { it.seconds?.takeIf(Double::isFinite) }
    val o = other.mapNotNull { it.seconds?.takeIf(Double::isFinite) }
    return if (f.isEmpty() || o.isEmpty()) null else median(o) - median(f)
}

/**
 * Lap [lapIndex]'s pass through [segmentId] as the comparison reads it; null when the corner was not
 * measured on it.
 */
fun SessionAnalysis.passValues(segmentId: String, lapIndex: Int): PassValues? {
    val m = cornerMetrics[segmentId]?.getOrNull(lapIndex) ?: return null
    val o = m.observation
    val coasting = cornerCoasting(segmentId, lapIndex)
    return PassValues(
        seconds = segmentSeconds(segmentId, lapIndex)?.takeIf { it.isFinite() },
        brakingPointMeters = o.brakingPointMeters,
        brakingProvenance = o.brakingProvenance,
        brakeReleaseMeters = o.brakeReleaseMeters,
        brakePressure = o.peakBrake,
        brakePressureUnit = o.peakBrakeUnit,
        peakDecelerationG = o.peakDecelerationG,
        entrySpeed = o.entrySpeed,
        minimumSpeed = o.minimumSpeed,
        exitSpeed = o.exitSpeed,
        speedUnit = o.speedUnit,
        pickupMeters = o.pickupMeters,
        pickupProvenance = o.pickupProvenance,
        coastingSeconds = coasting?.seconds,
        coastingProvenance = coasting?.provenance.orEmpty(),
        confidence = confidence.lap(segmentId, lapIndex).level,
        lineOffsetMeters = o.lineOffsetMeters,
        gpsAccuracyMeters = o.gpsAccuracyMeters,
    )
}

/** Which of [this]'s values are measured (FBBD-174), as the comparison needs it. */
fun SessionAnalysis.passProvenance(): PassProvenance = PassProvenance(
    speed = provenance.speed?.measured != false,
    braking = { method -> provenance.braking(method)?.measured != false && method == "measured" },
    pickup = { method -> provenance.pickup(method)?.measured != false && method == "measured" },
    brakePressure = provenance.brake?.measured != false,
    deceleration = provenance.acceleration?.measured != false,
    // Off both pedals: measured only when both pedal channels are.
    coasting = { method ->
        method == "measured" && provenance.brake?.measured != false && provenance.throttle?.measured != false
    },
)

internal fun median(values: List<Double>): Double {
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
}
