package com.flappedear.betterdriver.analysis.optimal

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.progress.GateCoverageToleranceMeters
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.ProjectedSample

// A composite lap as a lap (FBBD-544): the realistic optimal or the raw theoretical best laid out
// by distance like a driven lap, so a real lap can be compared with it and any channel drawn along
// it. Each part keeps its own lap's telemetry time, so a channel is read where that lap drove it;
// its time on the composite lap is the part's offset plus the time its lap took from the part's
// start. Every part is its own run: nothing joins two laps across a joint, and a GPS gap inside a
// part starts a new run as on the lap it comes from.

/** The lap index a comparison or map gives a composite lap: it is no timed lap of the session. */
const val CompositeLapIndex = -1

/** Progress closer than this to a boundary is on it. */
private const val BoundaryEpsilonMeters = 1e-6

/**
 * One segment's time on a composite lap (FBBD-544): segment [segmentId] ([name], a corner when
 * [corner]) from lap [lapNumber], [seconds] long. For the realistic optimal [seconds] is the
 * [RealisticSector.seconds]; for the raw theoretical best the segment's fastest time.
 */
data class CompositeSectorTime(
    val segmentId: String,
    val name: String,
    val corner: Boolean,
    val lapNumber: Int,
    val seconds: Double,
)

/** One part of a composite lap on its lap's trace: [runs] cover progress [fromMeters] to [toMeters]. */
internal class CompositePiece(
    val part: OptimalPart,
    val fromMeters: Double,
    val toMeters: Double,
    val runs: List<ProgressSegment>,
)

/**
 * The composite lap [kind] of [analysis] by distance (FBBD-544): every part's samples from its own
 * lap's projection ([SessionAnalysis.traces]), each with that lap's telemetry time, in track order.
 * Read a channel along it exactly as along a driven lap's trace (the speed with
 * [com.flappedear.betterdriver.analysis.compare.speedByDistance], any other channel the same way):
 * a channel the session lacks gives nothing, as on a driven lap. A new run starts at every joint
 * between parts and wherever the part's own lap has a GPS gap. Empty when there is no composite
 * ([optimalLap] says why).
 */
fun compositeTrace(analysis: SessionAnalysis, kind: OptimalKind = OptimalKind.RealisticOptimal): List<ProgressSegment> =
    compositePieces(analysis, kind)?.flatMap { it.runs }.orEmpty()

/**
 * The time of every segment on the composite lap [kind] of [analysis] (FBBD-544), in approved
 * order, for a "you / reference / difference" table by [CompositeSectorTime.segmentId]. Null when
 * there is no composite ([optimalLap] says why).
 */
fun compositeSectorTimes(
    analysis: SessionAnalysis,
    kind: OptimalKind = OptimalKind.RealisticOptimal,
): List<CompositeSectorTime>? {
    val lap = optimalLap(analysis, kind).lap ?: return null
    val parts = lap.parts.groupBy { it.segmentId }
    fun time(segmentId: String, lapNumber: Int?, seconds: Double?): CompositeSectorTime? {
        val pieces = parts[segmentId] ?: return null
        val first = pieces.first()
        return CompositeSectorTime(
            segmentId, first.name, first.corner, lapNumber ?: first.lapNumber,
            seconds ?: pieces.sumOf { it.seconds },
        )
    }
    return when (kind) {
        OptimalKind.RealisticOptimal -> analysis.realisticOptimal?.sectors.orEmpty()
            .mapNotNull { time(it.segmentId, it.lapNumber, it.seconds) }
        OptimalKind.RawTheoreticalBest -> analysis.theoreticalBest?.sectors.orEmpty()
            .mapNotNull { time(it.segmentId, it.sourceLapReference as? Int, it.seconds) }
    }
}

/**
 * The parts of composite [kind] on their laps' traces, in track order; null without a composite
 * or when a part's lap or sector timing cannot be found.
 */
@Suppress("ReturnCount")
internal fun compositePieces(analysis: SessionAnalysis, kind: OptimalKind): List<CompositePiece>? {
    val composite = optimalLap(analysis, kind).lap ?: return null
    val axis = analysis.axis ?: return null
    val length = axis.lengthMeters
    val laps = analysis.laps.timedLaps
    return composite.parts.map { part ->
        val index = laps.indexOfFirst { it.number == part.lapNumber }
        val lap = laps.getOrNull(index) ?: return null
        val sector = analysis.lapTimes.getOrNull(index)?.sector(part.segmentId) ?: return null
        val trace = analysis.traces.getOrNull(index) ?: return null
        // A segment over the line is two parts: after the line from the lap's start, and before
        // it to the lap's end (as OptimalPart.overTheLine and sector timing cut it).
        val (from, to) = when {
            !part.overTheLine -> sector.startProgressMeters to sector.endProgressMeters
            part.startTime == lap.startTelemetryTime -> 0.0 to sector.endProgressMeters
            else -> sector.startProgressMeters to length
        }
        CompositePiece(part, from, to, pieceRuns(trace, part, from, to, length))
    }
}

/**
 * The runs of [trace] from [from] to [to] metres, with [part]'s start and end crossings added where
 * the run that reaches them covers them (or, at the line, stops within the gate tolerance of it,
 * as sector timing counts it).
 */
private fun pieceRuns(
    trace: List<ProgressSegment>,
    part: OptimalPart,
    from: Double,
    to: Double,
    length: Double,
): List<ProgressSegment> {
    val covered = trace.filter { it.samples.isNotEmpty() }
    val runs = ArrayList<ProgressSegment>()
    covered.forEachIndexed { i, segment ->
        val inside = segment.samples.filter {
            it.valid && it.progressMeters > from && it.progressMeters < to &&
                it.telemetryTime > part.startTime && it.telemetryTime < part.endTime
        }
        val startsHere = reachesStart(segment, from, first = i == 0)
        val endsHere = reachesEnd(segment, to, length, last = i == covered.lastIndex)
        val samples = ArrayList<ProjectedSample>(inside.size + 2)
        if (startsHere && (inside.isNotEmpty() || endsHere)) samples += ProjectedSample(part.startTime, from, true)
        samples += inside
        if (endsHere && samples.isNotEmpty()) samples += ProjectedSample(part.endTime, to, true)
        if (samples.size >= 2) runs += ProgressSegment(samples)
    }
    return runs
}

/** Whether [segment] (the [first] of its lap) covers [from], or starts within the gate tolerance of the line at 0. */
private fun reachesStart(segment: ProgressSegment, from: Double, first: Boolean): Boolean {
    val start = segment.samples.first().progressMeters
    val end = segment.samples.last().progressMeters
    if (start <= from + BoundaryEpsilonMeters && end >= from) return true
    return from <= BoundaryEpsilonMeters && first && start <= GateCoverageToleranceMeters
}

/** Whether [segment] (the [last] of its lap) covers [to], or ends within the gate tolerance of the line at [length]. */
private fun reachesEnd(segment: ProgressSegment, to: Double, length: Double, last: Boolean): Boolean {
    val start = segment.samples.first().progressMeters
    val end = segment.samples.last().progressMeters
    if (start <= to && end >= to - BoundaryEpsilonMeters) return true
    return to >= length - BoundaryEpsilonMeters && last && end >= length - GateCoverageToleranceMeters
}
