package com.flappedear.betterdriver.analysis.compare

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.optimal.CompositeLapIndex
import com.flappedear.betterdriver.analysis.optimal.OptimalKind
import com.flappedear.betterdriver.analysis.optimal.compositePieces
import com.flappedear.betterdriver.analysis.optimal.optimalLap
import com.flappedear.betterdriver.analysis.progress.DeltaTiming
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.computeTimedDeltaSeries

/**
 * Compares timed lap [otherIndex] of [analysis] with its composite lap [kind] (FBBD-544): the
 * realistic optimal or the raw theoretical best as the reference, by distance as [compareLaps]
 * compares two driven laps. The composite's time at distance d is the offset of the part covering
 * d plus the time the part's own lap took from the part's start to d, so it runs 0 at the line to
 * the composite's lap time at the finish and is continuous across joints; a segment over the line
 * is its two parts (after the line from the lap's start, before it to the lap's end). The
 * reference speed is each part's lap's speed along the part. The result's [LapComparison.referenceIndex]
 * is [CompositeLapIndex] and its [LapComparison.referenceKind] is [kind].
 *
 * Null when the session has no axis, [otherIndex] is no timed lap, or there is no composite:
 * [optimalLap] (`optimalLap(analysis, kind).why`) says why.
 */
@Suppress("ReturnCount")
fun compareToComposite(
    analysis: SessionAnalysis,
    session: TelemetrySession,
    kind: OptimalKind,
    otherIndex: Int,
): LapComparison? {
    val axis = analysis.axis ?: return null
    val other = analysis.laps.timedLaps.getOrNull(otherIndex) ?: return null
    val otherTrace = analysis.traces.getOrNull(otherIndex) ?: return null
    val pieces = compositePieces(analysis, kind) ?: return null
    // The composite lap's own clock: telemetry time of each sample becomes its time on the composite.
    val clock = pieces.flatMap { piece ->
        piece.runs.map { run ->
            ProgressSegment(
                run.samples.mapTo(ArrayList(run.samples.size)) {
                    it.copy(telemetryTime = piece.part.offsetSeconds + (it.telemetryTime - piece.part.startTime))
                },
            )
        }
    }
    val total = pieces.lastOrNull()?.part?.let { it.offsetSeconds + it.seconds } ?: return null
    val timing = DeltaTiming(other.startTelemetryTime, other.endTelemetryTime, 0.0, total, axis.lengthMeters)
    val delta = computeTimedDeltaSeries(otherTrace, clock, ComparisonStepMeters, timing)
        .map { run -> run.map { ChartPoint(it.progressMeters, it.deltaSeconds) } }
    return LapComparison(
        CompositeLapIndex,
        otherIndex,
        axis.lengthMeters,
        delta,
        speedByDistance(session, pieces.flatMap { it.runs }),
        speedByDistance(session, otherTrace),
        referenceKind = kind,
    )
}
