package com.flappedear.betterdriver.analysis.focus

import com.flappedear.betterdriver.recorder.Confidence
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * [changes] in words: "Your 2 fastest passes braked 8 m later and carried 4 km/h more minimum
 * speed than your other 4." Numbers only at High confidence ([level]), and only for a change that is
 * itself [FocusChange.precise] (measured, in a known unit, from passes all graded High): any other is
 * said without its number. The pass counts are those the changes rest on ([FocusChange.fasterCount],
 * [FocusChange.otherCount]; [faster] and [other], the group sizes, where not known); when the
 * changes rest on different counts, none is said. Nothing when there is no difference worth a change.
 */
fun changeText(changes: List<FocusChange>, faster: Int, other: Int, level: Confidence): String {
    if (changes.isEmpty() || level == Confidence.LOW) return ""
    val precise = level == Confidence.HIGH
    val parts = changes.map { phrase(it, precise) }
    val joined = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    val counts = changes.map { c ->
        Pair(c.fasterCount.takeIf { it > 0 } ?: faster, c.otherCount.takeIf { it > 0 } ?: other)
    }.distinct().singleOrNull()
    val passes = if (precise && counts != null) "Your ${counts.first} fastest passes" else "Your fastest passes"
    val others = if (precise && counts != null) "your other ${counts.second}" else "your others"
    return "$passes $joined than $others."
}

@Suppress("CyclomaticComplexMethod") // One phrase for each kind of change.
private fun phrase(c: FocusChange, precise: Boolean): String {
    val more = c.delta > 0
    // Only a measured change in a known unit from passes all graded High carries its number (FBBD-177).
    val amount = if (precise && c.precise) amount(c) else ""
    return when (c.metric) {
        FocusMetric.BrakingPoint -> "braked ${amount}${if (more) "later" else "earlier"}"
        FocusMetric.MinimumSpeed -> "carried ${amount}${if (more) "more" else "less"} minimum speed"
        FocusMetric.ExitSpeed -> "left the corner ${amount}${if (more) "faster" else "slower"}"
        FocusMetric.EntrySpeed -> "carried ${amount}${if (more) "more" else "less"} speed in"
        FocusMetric.BrakeRelease -> "came off the brake ${amount}${if (more) "later" else "earlier"}"
        FocusMetric.BrakePressure, FocusMetric.PeakDeceleration -> "braked ${amount}${if (more) "harder" else "softer"}"
        FocusMetric.Coasting -> "rolled ${amount}${if (more) "longer" else "shorter"} off both pedals"
        FocusMetric.ThrottlePickup -> "went back on the throttle ${amount}${if (more) "later" else "earlier"}"
    }
}

/**
 * Why a focus corner names no change (FBBD-540), so the app never falls back to a sentence of its
 * own: too few passes to compare, or the [compared] braking, speeds and throttle alike, which leaves
 * the line. Nothing at Low confidence or without a reason.
 */
fun noChangeText(reason: NoChangeReason?, compared: List<FocusMetric>, level: Confidence): String {
    if (reason == null || level == Confidence.LOW) return ""
    return when (reason) {
        NoChangeReason.TooFewPasses -> "Too few passes to compare yet: drive it a few more laps."
        NoChangeReason.SameDriving -> {
            val parts = listOfNotNull(
                "braking".takeIf { compared.any { it in BrakingMetrics } },
                "speeds".takeIf { compared.any { it in SpeedMetrics } },
                "throttle".takeIf { compared.any { it in ThrottleMetrics } },
            )
            val alike = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
            "${alike.replaceFirstChar { it.uppercase() }} alike on your fastest passes: the difference is in the line."
        }
    }
}

private val BrakingMetrics = setOf(
    FocusMetric.BrakingPoint, FocusMetric.BrakeRelease, FocusMetric.BrakePressure, FocusMetric.PeakDeceleration,
)
private val SpeedMetrics = setOf(FocusMetric.EntrySpeed, FocusMetric.MinimumSpeed, FocusMetric.ExitSpeed)
private val ThrottleMetrics = setOf(FocusMetric.Coasting, FocusMetric.ThrottlePickup)

/**
 * "8 m ", "4 km/h ", "0.2 s ", "0.1 g ": the size of the difference, rounded to a whole number (one
 * at least), or to a tenth for seconds and g.
 */
private fun amount(c: FocusChange): String {
    val unit = c.unit.trim()
    if (unit == "s" || unit == "g") {
        val tenths = max(1, (abs(c.delta) * Tenths).roundToInt())
        return "${tenths / Tenths}.${tenths % Tenths} $unit "
    }
    val n = max(1, abs(c.delta).roundToInt())
    return "$n $unit "
}

private const val Tenths = 10
