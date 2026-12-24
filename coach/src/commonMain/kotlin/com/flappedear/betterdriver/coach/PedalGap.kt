package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.learning.CornerGap
import com.flappedear.betterdriver.analysis.learning.GapPass
import com.flappedear.betterdriver.analysis.learning.GapThresholds
import com.flappedear.betterdriver.analysis.learning.brakeToThrottleGaps
import com.flappedear.betterdriver.analysis.learning.microsOf
import com.flappedear.betterdriver.analysis.learning.secondsOf
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.analysis.review.trackFor
import com.flappedear.betterdriver.recorder.log.CoreLog
import com.flappedear.betterdriver.recorder.log.logInfo
import com.flappedear.betterdriver.recorder.log.logLine
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.timing.track.Track
import kotlin.math.abs

/**
 * The measured time off both pedals (FBBD-556) on the very pass that followed a brake-to-throttle cue:
 * [micros] from the brake let off to the accelerator pressed again, and [beforeMicros] on the pass the
 * cue was said from, null when that one was not measured. The live coach cannot tell it, so it is read
 * from the recorded pedals after the session (FBBD-417). One pass's own times, never a session's median.
 */
data class PedalGap(val micros: Long, val beforeMicros: Long? = null) {
    val seconds: Double get() = secondsOf(micros)
    val beforeSeconds: Double? get() = beforeMicros?.let(::secondsOf)

    /**
     * Whether the driver went from the brake to the throttle, as the cue asked: no gap left on this pass,
     * by the very test the analysis counts one by ([GapThresholds.isGap], a heuristic FBBD-420 has yet to
     * check). Read on this pass alone; how much shorter it got is in the card's words.
     */
    val move: Move get() = if (Thresholds.isGap(micros)) Move.NotDone else Move.Done
}

/** Whether this cue asked for brake to throttle and its corner was driven again: only then is there a gap to read. */
internal val ReviewedCue.asksPedalGap: Boolean
    get() = result != null && cue.kind == CueKind.Corner && cue.asked.any { it is Advice.BrakeToThrottle }

/**
 * This review with the time between the pedals measured for its brake-to-throttle cues ([PedalGap]), from
 * session [id] as [read] gives it with its samples, at one of [tracks]. Neither is asked for when no cue
 * needs it, so any other review stays as quick and small as its events. It analyses the whole session:
 * run it off the main thread. A session that cannot be read or analysed leaves those cues without data.
 */
@Suppress("TooGenericExceptionCaught") // Whatever the analysis throws, the rest of the review is still shown.
fun CueReview.measured(id: String, tracks: () -> List<Track>, read: () -> SessionData): CueReview {
    val asked = cues.count { it.asksPedalGap }
    if (asked == 0) return this
    return try {
        withPedalGaps(read(), tracks()).also { r ->
            logInfo(Tag, "session $id: ${r.cues.count { it.pedals != null }} of $asked brake-to-throttle cues measured")
        }
    } catch (e: Exception) {
        logLine(CoreLog.LevelWarn, Tag, "time between the pedals in session $id not measured", e)
        this
    }
}

/** [measured] on [data], read with its samples; as it was when the session is at none of [tracks]. */
internal fun CueReview.withPedalGaps(data: SessionData, tracks: List<Track>): CueReview {
    val track = trackFor(data, tracks)
    val origin = data.sampleSets.minOfOrNull { it.tMicros }
    if (track == null || origin == null) return this
    // The corners the track has now; nothing is stored, only opening the analysis does that.
    return withPedalGaps(analyzeSession(telemetrySessionOf(data, track), identity = track.identity), origin)
}

/**
 * [measured] on the session's [analysis]. [originMicros] is the session clock at its first sample, where
 * the analysis's seconds start.
 */
internal fun CueReview.withPedalGaps(analysis: SessionAnalysis, originMicros: Long): CueReview {
    val gaps = brakeToThrottleGaps(analysis)
    if (!gaps.available) return this
    val passes = DrivenPasses(analysis, gaps.corners, originMicros)
    return copy(cues = cues.map { if (it.asksPedalGap) it.copy(pedals = passes.gapAfter(it)) else it })
}

/**
 * Finds the pass a cue's result was measured on among the analysis's own. The two number laps and corners
 * apart (the timer counts the out lap and starts again with the coach; FBBD-450, FBBD-527), so a pass is
 * found by when it was driven, and its corner by the CornerId the cue logged. Anything short of exactly
 * one match gives nothing. All times here are the session clock's whole microseconds.
 */
private class DrivenPasses(analysis: SessionAnalysis, corners: List<CornerGap>, private val originMicros: Long) {
    /** Lap [lapIndex] through [corner], from [entry] to [exit]. */
    private class Pass(val corner: CornerGap, val lapIndex: Int, val entry: Long, val exit: Long)

    private val laps = analysis.laps.timedLaps

    /** Every lap's, also those that do not count: they have no gap, and must not pass for another's. */
    private val passes = corners.flatMap { c ->
        laps.indices.mapNotNull { i ->
            val s = analysis.lapTimes.getOrNull(i)?.sector(c.segmentId)
            val entry = s?.startTime
            val exit = s?.endTime
            if (entry != null && exit != null && exit > entry) Pass(c, i, clock(entry), clock(exit)) else null
        }
    }

    /** The gap on the pass right after [c]; null when it cannot be told which that was, or it has none. */
    fun gapAfter(c: ReviewedCue): PedalGap? {
        val after = c.result?.after
        val end = c.resultMicros
        if (after == null || end == null) return null
        // The coach's window over the corner ends when its result is logged.
        val start = end - after.timeMicros
        val pass = passOf(c.cue.cornerId, start..end, after.apexMicros?.let { start + it })
        return pass?.gap { originMicros + it.releaseMicros in start..end }
            ?.let { PedalGap(it.gapMicros, gapBefore(c, pass)?.gapMicros) }
    }

    /**
     * The one pass driven in [window]: through corner [id], or for a cue logged without one through the
     * corner the car was in at its slowest point, [apex]. Null with none, or more than one.
     */
    private fun passOf(id: String?, window: LongRange, apex: Long?): Pass? =
        passes.filter { p ->
            val driven = p.entry < window.last && p.exit > window.first
            driven && if (id != null) p.corner.segmentId == id else apex != null && apex in p.entry..p.exit
        }.singleOrNull()

    /**
     * The gap on the pass [c] was said from. That one has no time of its own in the log, only its lap: as
     * many laps before [after] as the coach counted, with no break between them, and over before the cue.
     */
    private fun gapBefore(c: ReviewedCue, after: Pass): GapPass? {
        val back = c.cue.before?.let { b -> c.result?.let { it.after.lap - b.lap } }
        val from = back?.takeIf { it > 0 }?.let { after.lapIndex - it }?.takeIf { it >= 0 } ?: return null
        val unbroken = laps.subList(from, after.lapIndex + 1).zipWithNext()
            .all { (a, b) -> abs(clock(b.startTelemetryTime) - clock(a.endTelemetryTime)) <= UnbrokenMicros }
        val pass = passes.singleOrNull { it.lapIndex == from && it.corner === after.corner }
        return pass?.takeIf { unbroken }?.gap { originMicros + it.throttleMicros <= c.cue.tMicros }
    }

    private fun Pass.gap(fits: (GapPass) -> Boolean): GapPass? =
        corner.passes.singleOrNull { it.lapNumber == laps[lapIndex].number }?.takeIf(fits)

    /** The analysis's [seconds] on the session clock. */
    private fun clock(seconds: Double): Long = originMicros + microsOf(seconds)
}

private const val Tag = "CueReview"

/** The next lap starts this close to a lap's end when the drive went on through the line. */
private const val UnbrokenMicros = 500_000L

private val Thresholds = GapThresholds()
