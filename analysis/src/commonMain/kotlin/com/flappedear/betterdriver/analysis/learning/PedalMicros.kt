package com.flappedear.betterdriver.analysis.learning

import kotlin.math.roundToLong

// The time between the pedals is compared in whole microseconds (FBBD-556), the recording's own clock.
// The analysis keeps times as seconds from the session's first sample, and the difference of two such
// numbers depends on where in the session they lie: the same 300 ms came out as 0.2999… at one start and
// as 0.3 or more at another, so one pass had a gap and the next, just as long, had none. The detector,
// the exercise's result and the coach review all measure and compare through here.

private const val MicrosPerSecond = 1_000_000.0

/** [seconds] in whole microseconds: a recorded time worked out as seconds gives back the clock's own number. */
fun microsOf(seconds: Double): Long = (seconds * MicrosPerSecond).roundToLong()

/** [micros] in seconds, to show or to store. */
fun secondsOf(micros: Long): Double = micros / MicrosPerSecond

/** The median of [micros]; between the middle two of an even count, down to a whole microsecond. 0 without any. */
fun medianMicros(micros: List<Long>): Long {
    if (micros.isEmpty()) return 0L
    val s = micros.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]).floorDiv(2L)
}
