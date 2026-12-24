package com.flappedear.betterdriver.timing.steering

/** One continuous group of completed releases followed by renewed lock. */
internal data class CorrectionCycles(val start: Int, val end: Int, val count: Int)

internal fun correctionCycles(samples: List<SteerSample>, wheel: DoubleArray, range: IntRange): List<CorrectionCycles> =
    runs(samples, range) { i ->
        val p = samples[i]
        wheel[i] > 0.0 && (p.tMicros == null || p.readingTime != null)
    }.mapNotNull { run ->
        var high = run.first
        var low = high
        var first: Int? = null
        var count = 0
        var last = high
        for (i in run) {
            if (wheel[i] >= wheel[high] && wheel[high] - wheel[low] < CorrectionDeg) {
                high = i
                low = i
            }
            if (wheel[i] < wheel[low]) low = i
            if (wheel[high] - wheel[low] >= CorrectionDeg && wheel[i] - wheel[low] >= CorrectionDeg) {
                if (sustained(samples, high..i)) {
                    count++
                    first = first ?: high
                    last = i
                }
                high = i
                low = i
            }
        }
        first?.let { CorrectionCycles(it, last, count) }
    }
