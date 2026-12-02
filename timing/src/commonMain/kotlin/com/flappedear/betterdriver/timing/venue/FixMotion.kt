package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.Xy
import kotlin.math.max

/**
 * The course is taken over at least this many metres, so that a fix or two of noise does not turn
 * it: at 1.5 m accuracy the course is then good to about 15 degrees.
 */
internal const val CourseBaselineMeters = 8.0

/** With a poor receiver the course is taken over this many times the fix accuracy instead. */
internal const val CourseBaselineSigmas = 6.0

/** Below this speed the car has no course: it may be rolling in the paddock or standing in noise. */
internal const val MinCourseSpeedMps = 2.0

/** A course older than this says nothing about the car now (a slow hairpin takes about that long). */
internal const val CourseMaxAgeMicros = 4_000_000L

/** No car on a circuit is faster: a wild speed from the receiver never opens the search window wider. */
internal const val MaxSpeedMps = 120.0

private const val MicrosPerSecond = 1e6

/**
 * How the car moves, from the fixes alone (FBBD-511): the step since the last fix, the speed, the
 * course over ground and the distance driven. Course and distance are taken over a baseline
 * ([CourseBaselineMeters]) and not fix to fix, so a standing car does not add up noise into metres and
 * a noisy fix does not turn the course.
 */
internal class FixMotion {
    private var last: Xy? = null
    private var anchor: Xy? = null
    private var courseMicros = Long.MIN_VALUE
    private var nowMicros = 0L

    /** Straight-line metres from the fix before to this one. */
    var stepMeters = 0.0
        private set

    var speedMps = 0.0
        private set

    /** Metres driven so far, counted in baselines. */
    var odometer = 0.0
        private set

    /** The unit direction of travel (x east, y north); only while [hasCourse]. */
    var courseX = 0.0
        private set
    var courseY = 0.0
        private set

    /** Whether the car is moving and its course is fresh. */
    val hasCourse: Boolean
        get() = speedMps >= MinCourseSpeedMps && nowMicros - courseMicros <= CourseMaxAgeMicros

    /**
     * Takes the fix at [p]. [dtMicros] is the time since the fix before, null for the first; after a
     * [gap] the course starts again, for the chord across a gap is not the way the car points.
     */
    fun update(p: Xy, fix: VenueFix, accuracy: Double, dtMicros: Long?, gap: Boolean) {
        val from = last
        nowMicros = fix.tMicros
        stepMeters = if (from == null) 0.0 else (p - from).length()
        val measured = if (dtMicros == null) 0.0 else stepMeters * MicrosPerSecond / dtMicros
        speedMps = (fix.speedMps?.takeIf { it.isFinite() } ?: measured).coerceIn(0.0, MaxSpeedMps)
        last = p
        val start = anchor
        if (start == null || gap) {
            if (gap) odometer += stepMeters
            anchor = p
            courseMicros = Long.MIN_VALUE
        } else {
            val leg = p - start
            val length = leg.length()
            if (length >= max(CourseBaselineMeters, CourseBaselineSigmas * accuracy)) {
                courseX = leg.x / length
                courseY = leg.y / length
                courseMicros = fix.tMicros
                odometer += length
                anchor = p
            }
        }
    }
}
