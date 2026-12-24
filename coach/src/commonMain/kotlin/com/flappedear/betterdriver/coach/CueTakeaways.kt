package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.analysis.takeaways.CornerTakeaway
import com.flappedear.betterdriver.analysis.takeaways.DriveTakeaways
import com.flappedear.betterdriver.analysis.takeaways.TakeawayPass
import com.flappedear.betterdriver.recorder.RecorderEvent
import kotlin.math.max
import kotlin.math.min

/**
 * A corner cue laid over the drive's corners (FBBD-531): the analysis pass right after it ([after]),
 * the one it was said from ([before], the corner's last pass before the cue) and the cue itself with
 * whether it was done ([ReviewedCue.result]). Done or not is not the same as the corner being quicker
 * (FBBD-530): [after] gives the time.
 */
data class CornerCue(val cue: ReviewedCue, val before: TakeawayPass?, val after: TakeawayPass)

/** One corner of the drive and the cues said for it, in the order said. */
data class CoachedCorner(val corner: CornerTakeaway, val cues: List<CornerCue>)

/**
 * The drive's takeaways with the coach's cues on the corners they were about (FBBD-531). A cue is placed
 * by when its corner was driven, not by the number it said: the coach's numbering may not be the
 * track's (FBBD-527), and a real track's corners may have no names at all. [unplaced] counts the corner
 * cues with a result that no corner pass of the analysis matched.
 */
data class CoachedTakeaways(val drive: DriveTakeaways, val corners: List<CoachedCorner>, val unplaced: Int) {
    fun corner(cornerId: String): CoachedCorner? = corners.firstOrNull { it.corner.cornerId == cornerId }

    companion object {
        private const val MicrosPerSecond = 1_000_000.0

        /**
         * [drive] with the corner cues of [events] laid over it. [originMicros] is the session clock of
         * the first sample, where the analysis's telemetry seconds start.
         *
         * A cue's pass after it is measured over the coach's window, which ends when its result is
         * logged and lasts [CornerPass.timeMicros] of the pass: the analysis corner whose pass overlaps
         * that window most is the corner the cue was about.
         */
        fun of(drive: DriveTakeaways, events: List<RecorderEvent>, originMicros: Long): CoachedTakeaways {
            val review = CueReview.of(events)
            val results = events.filter { it.kind == CoachEvents.RESULT }
                .mapNotNull { e -> CoachEvents.parseResult(e.text)?.let { it to e.tMicros } }
            val passes = drive.corners.flatMap { k -> k.passes.map { k to it } }
            val placed = mutableMapOf<String, MutableList<CornerCue>>()
            var unplaced = 0
            for (c in review.cues.filter { it.timedResult != null && it.cue.kind == CueKind.Corner }) {
                val r = c.timedResult!!
                val logged = results.filter { it.first == r && it.second >= c.cue.tMicros }.minOfOrNull { it.second }
                val end = logged?.let { (it - originMicros) / MicrosPerSecond }
                val match = end?.let { e ->
                    val start = e - r.after.timeMicros / MicrosPerSecond
                    passes.map { (k, p) -> Triple(k, p, overlap(p, start, e)) }
                        .filter { it.third > 0 }.maxByOrNull { it.third }
                }
                if (match == null) {
                    unplaced++
                } else {
                    val (corner, after) = match
                    val said = (c.cue.tMicros - originMicros) / MicrosPerSecond
                    val before = corner.passes.filter { (it.exitTime ?: Double.MAX_VALUE) <= said }
                        .maxByOrNull { it.exitTime!! }
                    placed.getOrPut(corner.cornerId) { mutableListOf() } += CornerCue(c, before, after)
                }
            }
            val corners = drive.corners.map { CoachedCorner(it, placed[it.cornerId].orEmpty()) }
            return CoachedTakeaways(drive, corners, unplaced)
        }

        /** Seconds of pass [p] inside [start]..[end]; 0 for a pass without its times. */
        private fun overlap(p: TakeawayPass, start: Double, end: Double): Double {
            val a = p.entryTime
            val b = p.exitTime
            return if (a == null || b == null) 0.0 else max(0.0, min(b, end) - max(a, start))
        }
    }
}
