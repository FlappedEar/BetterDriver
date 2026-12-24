package com.flappedear.betterdriver.analysis.focus

import com.flappedear.betterdriver.analysis.confidence.MinimumSupportingLaps
import com.flappedear.betterdriver.analysis.data.metresPerSecondPerSpeedUnit
import com.flappedear.betterdriver.analysis.data.sameSpeedUnit
import com.flappedear.betterdriver.recorder.Confidence
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// One comparison of how faster and slower passes through a corner were driven (FBBD-540), shared by
// the drive's takeaways, the next-session focus and the live coach's tolerances: where the brake went
// on and came off, how hard, the speed in, at the slowest point and out, how long the car rolled off
// both pedals, and where the throttle went back on. A difference counts when it is beyond what the
// channel repeats to and big enough to explain a real part of the time to gain, so a 0.1 s corner
// names a few km/h or metres where a fixed threshold named nothing. Similar readings only
// describe the metrics compared. Position has its own evidence requirement (FBBD-557).

/** A difference counts when it alone would explain this share of the time to gain. */
const val ChangeExplainShare = 0.5

/** A measured speed (from the receiver or the car) repeats to this share of itself over a few passes. */
const val MeasuredSpeedFloorFraction = 0.01

/** A speed worked out from positions repeats only to this share. */
const val CalculatedSpeedFloorFraction = 0.02

/** A pedal point read from its pedal channel repeats to this many metres (10 Hz at 100 km/h is 2.8 m). */
const val MeasuredPointFloorMeters = 3.0

/** A pedal point inferred from the acceleration repeats only to this many metres. */
const val InferredPointFloorMeters = FocusChangeBrakingMeters

/** Coasting times closer than this are the same. */
const val CoastingFloorSeconds = 0.1

/** A coasting difference of this much always counts. */
const val CoastingCapSeconds = 0.3

/** Peak brake pressures closer than this share of the pressure are the same. */
const val BrakePressureFraction = 0.05

/** Peak decelerations closer than this many g are the same. */
const val DecelerationFloorG = 0.05

/** At most this many differences are named for one corner: the driver works on few things at once. */
const val MaxCornerChanges = 3

/**
 * What the values of a comparison repeat to: below these a difference is noise. [Medians] for groups
 * of passes after the drive; [SinglePass] for one pass against one target, as the live coach compares
 * (one pass repeats less well than a median, so its floors are those of the coach's own tolerances).
 */
data class ComparisonFloors(
    val measuredSpeedFraction: Double = MeasuredSpeedFloorFraction,
    val calculatedSpeedFraction: Double = CalculatedSpeedFloorFraction,
    val measuredPointMeters: Double = MeasuredPointFloorMeters,
    val inferredPointMeters: Double = InferredPointFloorMeters,
) {
    companion object {
        val Medians = ComparisonFloors()
        val SinglePass = ComparisonFloors(
            measuredSpeedFraction = SinglePassSpeedFloorFraction,
            calculatedSpeedFraction = FocusChangeSpeedFraction,
            measuredPointMeters = InferredPointFloorMeters,
            inferredPointMeters = SinglePassInferredPointMeters,
        )
    }
}

/** One measured pass repeats its speed to this share (2 km/h at 100 km/h). */
const val SinglePassSpeedFloorFraction = 0.02

/** One pass's braking point inferred from GPS deceleration repeats to this many metres. */
const val SinglePassInferredPointMeters = 8.0

/**
 * One pass through a corner as the comparison reads it. Points are metres along the lap (later is
 * more); speeds in [speedUnit]. Null where the pass has no value. [brakingProvenance] and
 * [pickupProvenance] are `measured` (the pedal channel) or `inferred` (the acceleration), and only
 * passes found the same way are compared. [confidence] is how far the lap can be trusted in the
 * corner (FBBD-177).
 */
data class PassValues(
    val seconds: Double? = null,
    val brakingPointMeters: Double? = null,
    val brakingProvenance: String = "",
    /** Where the brake came off (the end of the braking episode), with [brakingProvenance]. */
    val brakeReleaseMeters: Double? = null,
    /** The highest brake pedal reading of the braking episode, in [brakePressureUnit]; null without a brake channel. */
    val brakePressure: Double? = null,
    val brakePressureUnit: String = "",
    /** The highest deceleration of the braking episode, g (positive). */
    val peakDecelerationG: Double? = null,
    val entrySpeed: Double? = null,
    val minimumSpeed: Double? = null,
    val exitSpeed: Double? = null,
    val speedUnit: String = "",
    val pickupMeters: Double? = null,
    val pickupProvenance: String = "",
    /** Time off both pedals through the corner. */
    val coastingSeconds: Double? = null,
    val coastingProvenance: String = "",
    val confidence: Confidence = Confidence.HIGH,
    /** Signed lateral position at the same corner reference, and its horizontal uncertainty. */
    val lineOffsetMeters: Double? = null,
    val gpsAccuracyMeters: Double? = null,
)

/**
 * Which values the comparison may say with a number (FBBD-174): [speed] measured, a pedal point
 * found by a method ("measured" or "inferred") from a measured channel ([braking], [pickup]),
 * [brakePressure] and [deceleration] channels measured, coasting found by a method ([coasting]).
 */
data class PassProvenance(
    val speed: Boolean = true,
    val braking: (String) -> Boolean = { it == "measured" },
    val pickup: (String) -> Boolean = { it == "measured" },
    val brakePressure: Boolean = true,
    val deceleration: Boolean = true,
    val coasting: (String) -> Boolean = { it == "measured" },
)

/** Why a corner's comparison names no change; [code] is what the apps translate. */
enum class NoChangeReason(val code: String) {
    /** Too few passes with values to compare: drive it more before a change can be named. */
    TooFewPasses("tooFewPasses"),

    /** Legacy code for no detectable change in the compared metrics. The cause remains open. */
    SameDriving("sameDriving"),
}

/**
 * The comparison of a corner's faster passes with the others: the [changes] worth making (at most
 * [MaxCornerChanges], the largest against their thresholds, in the order the corner is driven), the
 * [compared] metrics (those both groups had enough values for), the [gainSeconds] it was scaled to,
 * and [noChange] when [changes] is empty.
 */
data class PassComparison(
    val changes: List<FocusChange>,
    val compared: List<FocusMetric>,
    val gainSeconds: Double?,
    val noChange: NoChangeReason?,
    val separatedLines: Boolean = false,
) {
    companion object {
        val TooFew = PassComparison(emptyList(), emptyList(), null, NoChangeReason.TooFewPasses)
    }
}

/** The metrics in the order a corner is driven. */
val DrivingOrder: List<FocusMetric> = listOf(
    FocusMetric.BrakingPoint,
    FocusMetric.BrakePressure,
    FocusMetric.PeakDeceleration,
    FocusMetric.EntrySpeed,
    FocusMetric.BrakeRelease,
    FocusMetric.MinimumSpeed,
    FocusMetric.Coasting,
    FocusMetric.ThrottlePickup,
    FocusMetric.ExitSpeed,
)

/**
 * Compares [faster] passes with [other] ones. Each group needs [minimumFaster] (faster) and
 * [minimumOther] (other) passes with a value for a metric to compare it: a median of one is no
 * median (FBBD-177), so both are [MinimumSupportingLaps] for the next-session focus; the drive's best
 * pass against its usual one takes [minimumFaster] 1, and the live coach one pass against its target.
 * [gainSeconds] is the time the faster passes gain (null: the fixed thresholds of before).
 *
 * Which passes are [faster] is the caller's choice (FBBD-544): the next-session focus and the
 * takeaways take the corner's fastest passes, whichever laps drove them, so a single best pass is
 * the raw theoretical best's piece of the corner. To compare with the realistic optimal instead, a
 * caller would pass the pass from the lap the realistic optimal chose for the corner
 * ([com.flappedear.betterdriver.analysis.optimal.compositeSectorTimes]), whose joints with its
 * neighbours were checked; no caller does yet.
 */
// The groups, the time, the provenance and how much evidence each side needs; one block per metric,
// in the order the corner is driven.
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
fun comparePasses(
    faster: List<PassValues>,
    other: List<PassValues>,
    gainSeconds: Double?,
    provenance: PassProvenance = PassProvenance(),
    minimumFaster: Int = MinimumSupportingLaps,
    minimumOther: Int = MinimumSupportingLaps,
    floors: ComparisonFloors = ComparisonFloors.Medians,
): PassComparison {
    val gain = gainSeconds?.takeIf { it.isFinite() && it > 0.0 }
    val cornerSeconds = other.mapNotNull { it.seconds?.takeIf(Double::isFinite) }
        .takeIf { it.isNotEmpty() }?.let(::median)
    val unit = (faster + other).firstOrNull { it.speedUnit.isNotBlank() }?.speedUnit.orEmpty()
    val sameUnit = (faster + other).all { sameSpeedUnit(it.speedUnit, unit) }
    val referenceMps = other.mapNotNull { it.entrySpeed ?: it.minimumSpeed }.takeIf { it.isNotEmpty() }
        ?.let { median(it) * (metresPerSecondPerSpeedUnit(unit) ?: 0.0) }?.takeIf { it > 0.0 }

    class Found(val change: FocusChange, val weight: Double)
    val compared = mutableListOf<FocusMetric>()
    val found = mutableListOf<Found>()

    fun consider(
        metric: FocusMetric,
        unitOf: String,
        measured: Boolean,
        threshold: (other: Double) -> Double,
        read: (PassValues) -> Double?,
        keep: (PassValues) -> Boolean = { true },
    ): Boolean {
        val (f, fLevel) = values(faster.filter(keep), read)
        val (o, oLevel) = values(other.filter(keep), read)
        if (f.size < minimumFaster || o.size < minimumOther) return false
        compared += metric
        val change = FocusChange(metric, median(o), median(f), unitOf, measured, f.size, o.size, minOf(fLevel, oLevel))
        val limit = threshold(change.other)
        if (change.delta != 0.0 && abs(change.delta) >= limit && limit > 0.0) {
            found += Found(change, abs(change.delta) / limit)
        }
        return true
    }

    fun pointLimit(measured: Boolean): Double = scaledThreshold(
        if (measured) floors.measuredPointMeters else floors.inferredPointMeters,
        FocusChangeBrakingMeters,
        referenceMps?.let { metresToExplain(gain, it) },
    )

    fun speedLimit(otherValue: Double): Double = scaledThreshold(
        (if (provenance.speed) floors.measuredSpeedFraction else floors.calculatedSpeedFraction) * abs(otherValue),
        FocusChangeSpeedFraction * abs(otherValue),
        speedToExplain(gain, cornerSeconds, otherValue),
    )

    // Pedal points: measured ones when both groups have them, else inferred; never the two mixed.
    for (method in listOf("measured", "inferred")) {
        val measuredMethod = method == "measured"
        val same = { p: PassValues -> p.brakingProvenance == method }
        if (consider(
                FocusMetric.BrakingPoint, "m", provenance.braking(method), { pointLimit(measuredMethod) },
                PassValues::brakingPointMeters, same,
            )
        ) {
            consider(
                FocusMetric.BrakeRelease, "m", provenance.braking(method), { pointLimit(measuredMethod) },
                PassValues::brakeReleaseMeters, same,
            )
            break
        }
    }
    val pressureUnit = (faster + other).firstOrNull { it.brakePressure != null }?.brakePressureUnit.orEmpty()
    consider(
        FocusMetric.BrakePressure, pressureUnit, provenance.brakePressure,
        { BrakePressureFraction * abs(it) }, PassValues::brakePressure, { it.brakePressureUnit == pressureUnit },
    )
    // The pedal says how hard when there is one; the deceleration only without it.
    if (FocusMetric.BrakePressure !in compared) {
        consider(
            FocusMetric.PeakDeceleration, "g", provenance.deceleration, { DecelerationFloorG },
            PassValues::peakDecelerationG,
        )
    }
    if (sameUnit) {
        consider(FocusMetric.EntrySpeed, unit, provenance.speed, ::speedLimit, PassValues::entrySpeed)
        consider(FocusMetric.MinimumSpeed, unit, provenance.speed, ::speedLimit, PassValues::minimumSpeed)
        consider(FocusMetric.ExitSpeed, unit, provenance.speed, ::speedLimit, PassValues::exitSpeed)
    }
    for (method in listOf("measured", "inferred")) {
        if (consider(
                FocusMetric.Coasting, "s", provenance.coasting(method),
                { max(CoastingFloorSeconds, min(CoastingCapSeconds, gain ?: CoastingCapSeconds)) },
                PassValues::coastingSeconds, { it.coastingProvenance == method },
            )
        ) {
            break
        }
    }
    for (method in listOf("measured", "inferred")) {
        if (consider(
                FocusMetric.ThrottlePickup, "m", provenance.pickup(method), { pointLimit(method == "measured") },
                PassValues::pickupMeters, { it.pickupProvenance == method },
            )
        ) {
            break
        }
    }
    val changes = found.sortedByDescending { it.weight }.take(MaxCornerChanges).map { it.change }
        .sortedBy { DrivingOrder.indexOf(it.metric) }
    val ordered = compared.distinct().sortedBy { DrivingOrder.indexOf(it) }
    val reason = when {
        changes.isNotEmpty() -> null
        ordered.isEmpty() -> NoChangeReason.TooFewPasses
        else -> NoChangeReason.SameDriving
    }
    val separated = reason == NoChangeReason.SameDriving && gain != null && separatedLines(faster, other)
    return PassComparison(changes, ordered, gain, reason, separated)
}

/** A line hypothesis needs repeated positions. Even the closest passes of the two groups
 * must remain separated once each reading is widened by its own GPS uncertainty. */
private fun separatedLines(faster: List<PassValues>, other: List<PassValues>): Boolean {
    fun band(group: List<PassValues>): ClosedFloatingPointRange<Double>? {
        if (group.size < MinimumSupportingLaps) return null
        val ranges = group.mapNotNull { pass ->
            val position = pass.lineOffsetMeters?.takeIf(Double::isFinite)
            val error = pass.gpsAccuracyMeters?.takeIf { it.isFinite() && it > 0.0 }
            if (position == null || error == null || pass.confidence == Confidence.LOW) null
            else (position - error)..(position + error)
        }
        return if (ranges.size == group.size) ranges.minOf { it.start }..ranges.maxOf { it.endInclusive } else null
    }
    val fast = band(faster)
    val rest = band(other)
    if (fast == null || rest == null) return false
    return fast.endInclusive < rest.start || rest.endInclusive < fast.start
}

/** The values of [passes] that [value] gives, finite, with the lowest confidence of the passes they come from. */
private fun values(passes: List<PassValues>, value: (PassValues) -> Double?): Pair<List<Double>, Confidence> {
    val used = passes.mapNotNull { p -> value(p)?.takeIf { it.isFinite() }?.let { it to p.confidence } }
    return used.map { it.first } to Confidence.lowest(used.map { it.second })
}

/**
 * The threshold a difference must reach (FBBD-540): what it takes to [explain] a real part of the
 * time to gain, but never below [floor] (what the values repeat to) nor above [cap] (the fixed
 * threshold of before, so no change named before is lost); [cap] when nothing is to explain.
 * The next-session focus, the takeaways and the live coach all threshold this way.
 */
fun scaledThreshold(floor: Double, cap: Double, explain: Double?): Double = max(floor, min(cap, explain ?: cap))

/**
 * The speed difference that explains [ChangeExplainShare] of [gainSeconds] over a corner taken in
 * [cornerSeconds] at about [speed] (the same unit back): a pass [gainSeconds] quicker is that much
 * quicker on average. Null when any is unknown.
 */
fun speedToExplain(gainSeconds: Double?, cornerSeconds: Double?, speed: Double): Double? {
    val gain = gainSeconds?.takeIf { it > 0.0 }
    val corner = cornerSeconds?.takeIf { it > 0.0 }
    return if (gain == null || corner == null) null else ChangeExplainShare * gain / corner * abs(speed)
}

/**
 * The distance a pedal point moves to explain [ChangeExplainShare] of [gainSeconds] at
 * [metresPerSecond]; null when unknown.
 */
fun metresToExplain(gainSeconds: Double?, metresPerSecond: Double): Double? =
    gainSeconds?.takeIf { it > 0.0 }?.let { ChangeExplainShare * it * metresPerSecond }
