package com.flappedear.betterdriver.analysis.compare

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.data.upperBound
import com.flappedear.betterdriver.analysis.optimal.CompositeLapIndex
import com.flappedear.betterdriver.analysis.optimal.OptimalKind
import com.flappedear.betterdriver.analysis.progress.DeltaTiming
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.computeTimedDeltaSeries

/** Delta samples every this many metres. */
const val ComparisonStepMeters = 5.0

/** Target number of points per lap. Gap boundaries take precedence. */
const val MaxSpeedPoints = 1500

/** One chart point: distance from the start/finish line and a value. */
data class ChartPoint(val distanceMeters: Double, val value: Double)

/**
 * Two laps of one session by distance on the session's axis (FBBD-102): [delta] is the other
 * lap's time minus the reference lap's (positive: the other lap is behind), [referenceSpeed] and
 * [otherSpeed] are km/h. Each list holds runs of continuous coverage; a GPS gap starts a new run.
 * The reference is timed lap [referenceIndex], or, when [referenceKind] is set (FBBD-544,
 * [compareToComposite]), that composite lap, with [referenceIndex] [CompositeLapIndex].
 */
data class LapComparison(
    val referenceIndex: Int,
    val otherIndex: Int,
    val lengthMeters: Double,
    val delta: List<List<ChartPoint>>,
    val referenceSpeed: List<List<ChartPoint>>,
    val otherSpeed: List<List<ChartPoint>>,
    val referenceKind: OptimalKind? = null,
)

/**
 * Compares timed laps [otherIndex] and [referenceIndex] (indices into the session's timed laps)
 * of [analysis], computed from [session]. Null when the session has no axis.
 */
@Suppress("ReturnCount")
fun compareLaps(
    analysis: SessionAnalysis,
    session: TelemetrySession,
    referenceIndex: Int,
    otherIndex: Int,
): LapComparison? {
    val axis = analysis.axis ?: return null
    val laps = analysis.laps.timedLaps
    if (referenceIndex !in laps.indices || otherIndex !in laps.indices) return null
    val reference = laps[referenceIndex]
    val other = laps[otherIndex]
    val timing = DeltaTiming(
        other.startTelemetryTime, other.endTelemetryTime,
        reference.startTelemetryTime, reference.endTelemetryTime,
        axis.lengthMeters,
    )
    val delta = computeTimedDeltaSeries(
        analysis.traces[otherIndex], analysis.traces[referenceIndex], ComparisonStepMeters, timing,
    ).map { run -> run.map { ChartPoint(it.progressMeters, it.deltaSeconds) } }
    return LapComparison(
        referenceIndex,
        otherIndex,
        axis.lengthMeters,
        delta,
        speedByDistance(session, analysis.traces[referenceIndex]),
        speedByDistance(session, analysis.traces[otherIndex]),
    )
}

/**
 * Split the projected speed trace at missing data and piece boundaries before thinning. Keep both
 * ends of every run (even if those alone exceed [maxPoints]) and share the rest proportionally.
 */
fun speedByDistance(
    session: TelemetrySession,
    trace: List<ProgressSegment>,
    maxPoints: Int = MaxSpeedPoints,
): List<List<ChartPoint>> {
    val channel = session.channel(Aliases.SPEED) ?: return emptyList()
    val runs = trace.flatMap { channel.speedRuns(it) }
    return thinRuns(runs, maxPoints)
}

private fun thinRuns(runs: List<List<ChartPoint>>, maxPoints: Int): List<List<ChartPoint>> {
    val total = runs.sumOf { it.size }
    if (total <= maxPoints) return runs
    val ends = runs.sumOf { minOf(2, it.size) }
    val budget = (maxPoints.coerceAtLeast(ends) - ends).toLong()
    val interior = (total - ends).coerceAtLeast(1)
    var remainder = 0L
    return runs.map { run ->
        if (run.size <= 2) return@map run
        remainder += (run.size - 2) * budget
        val intervals = 1 + (remainder / interior).toInt()
        remainder %= interior
        List(intervals + 1) { i -> run[(i.toLong() * run.lastIndex / intervals).toInt()] }
    }
}

private fun TelemetryChannel.speedRuns(segment: ProgressSegment): List<List<ChartPoint>> {
    val runs = mutableListOf<List<ChartPoint>>()
    var run = mutableListOf<ChartPoint>()
    var previous = 0.0
    for (sample in segment.samples) {
        val time = sample.telemetryTime
        val speed = if (sample.valid) valueAt(time) else null
        if (run.isNotEmpty() && (speed == null || gapBetween(previous, time))) {
            runs += run
            run = mutableListOf()
        }
        if (speed != null) run += ChartPoint(sample.progressMeters, speed)
        previous = time
    }
    if (run.isNotEmpty()) runs += run
    return runs
}

// A faster speed channel can have a dropout strictly between two valid projected GPS samples.
private fun TelemetryChannel.gapBetween(from: Double, to: Double): Boolean {
    var i = upperBound(timestamps, from)
    while (i < sampleCount && timestamps[i] <= to) {
        if (!values[i].isFinite() || timestamps[i] - timestamps[i - 1] > gapThreshold()) return true
        i++
    }
    return to < from
}
