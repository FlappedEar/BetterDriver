package com.flappedear.betterdriver.timing.steering

import kotlin.math.abs

// Observation thresholds, pending labelled driving data (FBBD-571).
internal const val MaxFrameGapUs = 200_000L
internal const val MinHoldUs = 80_000L
private const val MinReadings = 3
private const val MinExtentMeters = 2.0
private const val ReversalBend = 0.002
private const val NextBendMeters = 12.0

/** Remove a single excursion and preserve a sustained step and the original sign. */
internal fun cleanWheel(samples: List<SteerSample>, side: Double): DoubleArray {
    val wheel = DoubleArray(samples.size) { samples[it].wheelDeg * side }
    for (i in 1 until samples.lastIndex) {
        val a = samples[i - 1].wheelDeg * side
        val b = samples[i + 1].wheelDeg * side
        if (abs(a - b) < CorrectionDeg && abs(wheel[i] - (a + b) / 2) >= CorrectionDeg) {
            wheel[i] = (a + b) / 2
        }
    }
    return wheel
}

internal fun consecutive(a: SteerSample, b: SteerSample): Boolean {
    val t = a.tMicros
    val u = b.tMicros
    return b.along > a.along && when {
        t == null && u == null -> b.along - a.along <= NextBendMeters
        t == null || u == null -> false
        else -> u - t in 1..MaxFrameGapUs
    }
}

/** Multiple interpolated stations or held fixes from one wheel packet count only once. */
internal fun sustained(samples: List<SteerSample>, run: IntRange): Boolean {
    if (run.last - run.first + 1 < MinReadings) return false
    val a = samples[run.first]
    val b = samples[run.last]
    val start = a.readingTime
    val end = b.readingTime
    return when {
        a.tMicros == null -> b.along - a.along >= MinExtentMeters
        start == null || end == null || end - start < MinHoldUs -> false
        else -> {
            val times = run.mapNotNull { samples[it].readingTime }
            times.size == run.last - run.first + 1 && times.distinct().size >= MinReadings &&
                times.zipWithNext().all { (a, b) -> b - a in 0..MaxFrameGapUs }
        }
    }
}

internal fun runs(samples: List<SteerSample>, range: IntRange, matches: (Int) -> Boolean): List<IntRange> {
    val result = mutableListOf<IntRange>()
    var start: Int? = null
    for (i in range) {
        val active = matches(i)
        if (start != null && (!active || !consecutive(samples[i - 1], samples[i]))) {
            result += start until i
            start = null
        }
        if (active && start == null) start = i
    }
    if (start != null) result += start..range.last
    return result
}

/** Stop at the next sustained bend. The wheel normally leads the trajectory through a chicane. */
internal fun turnEnd(samples: List<SteerSample>, side: Double, first: Int): Int {
    val change = runs(samples, first..samples.lastIndex) {
        (samples[it].bendPerMeter ?: 0.0) * side < -ReversalBend
    }.firstOrNull { it.last > it.first } ?: return samples.lastIndex
    var end = change.first - 1
    while (end >= first && samples[change.first].along - samples[end].along <= NextBendMeters) end--
    return end
}

internal fun oppositeLock(samples: List<SteerSample>, side: Double, first: Int): List<IntRange> {
    val end = turnEnd(samples, side, first)
    return runs(samples, first..end) {
        val p = samples[it]
        val angle = if (p.motion == null) p.wheelDeg else p.motion[MotionAxis.WheelDeg]?.value
        angle != null && angle * side <= -CountersteerDeg
    }.filter { sustained(samples, it) && stillTurning(samples, side, it) }
}

internal fun List<SteerSample>.continuousWheel(range: IntRange): Boolean =
    !range.isEmpty() && this[range.first].tMicros != null && sustained(this, range) &&
        range.all { i -> this[i].readingTime != null && (i == range.first || consecutive(this[i - 1], this[i])) }

/** An unrelated steering movement far down the straight does not belong to this corner. */
private fun stillTurning(samples: List<SteerSample>, side: Double, run: IntRange): Boolean {
    if (samples.none { it.bendPerMeter != null }) return true
    val first = samples[run.first].along
    return (0..run.last).any { i ->
        val s = samples[i]
        first - s.along <= NextBendMeters && (s.bendPerMeter ?: 0.0) * side >= ReversalBend
    }
}
