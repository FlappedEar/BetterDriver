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
 * by track identity and lap, with a guarded time match for older recordings. Spoken turn numbers
 * can differ from analysis numbers (FBBD-527). [unplaced] counts the corner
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
         * The result timestamp comes from the same restart-aware pairing as the review.
         */
        fun of(drive: DriveTakeaways, events: List<RecorderEvent>, originMicros: Long): CoachedTakeaways {
            val results = mutableListOf<Pair<ReviewedCue, Double>>()
            CueReview.paired(events) { cue, time ->
                if (cue.cue.kind == CueKind.Corner) results += cue to (time - originMicros) / MicrosPerSecond
            }
            // The live counter includes the out-lap and can restart. Locate the analysis lap by
            // the measured pass interval on the session clock, including corners across the line.
            val passes = drive.corners.flatMap { k -> k.passes.map { k to it } }
            val placed = mutableMapOf<String, MutableList<CornerCue>>()
            var unplaced = 0
            for ((c, end) in results.sortedBy { it.first.cue.tMicros }) {
                val match = match(c, drive.identityRevision, passes, end)
                if (match == null) {
                    unplaced++
                } else {
                    val (corner, after) = match
                    val said = (c.cue.tMicros - originMicros) / MicrosPerSecond
                    val before = corner.passes.filter {
                        it.lapNumber < after.lapNumber && (it.exitTime ?: Double.MAX_VALUE) <= said
                    }.maxByOrNull { it.exitTime!! }
                    placed.getOrPut(corner.cornerId) { mutableListOf() } += CornerCue(c, before, after)
                }
            }
            val corners = drive.corners.map { CoachedCorner(it, placed[it.cornerId].orEmpty()) }
            return CoachedTakeaways(drive, corners, unplaced)
        }

        private const val MinWindowShare = 0.40
        private const val MinPassShare = 0.50
        private const val MaxRunnerUpShare = 0.90

        /** Only the cue and its result share a lap counter. A known revision mismatch is not a time fallback. */
        private fun match(
            reviewed: ReviewedCue,
            revision: Int?,
            passes: List<Pair<CornerTakeaway, TakeawayPass>>,
            end: Double,
        ): Pair<CornerTakeaway, TakeawayPass>? {
            val cue = reviewed.cue
            val after = checkNotNull(reviewed.result).after
            val seconds = after.timeMicros / MicrosPerSecond
            val incompatible = cue.identityRevision != null && revision != null && cue.identityRevision != revision
            val differentPass = cue.lap != after.lap || cue.corner != after.corner
            if (incompatible || differentPass || seconds <= 0.0) return null
            val id = cue.cornerId
            val candidates = if (id == null) passes else passes.filter { (k, _) -> k.cornerId == id }
            val exact = cue.cornerId != null && revision != null && revision == cue.identityRevision
            return byOverlap(candidates, end, seconds, exact)
        }

        private fun byOverlap(
            candidates: List<Pair<CornerTakeaway, TakeawayPass>>,
            end: Double,
            seconds: Double,
            exact: Boolean,
        ): Pair<CornerTakeaway, TakeawayPass>? {
            val ranked = candidates.mapNotNull { candidate ->
                val overlap = coverage(candidate.second, end, seconds)
                if (overlap > 0) candidate to overlap else null
            }.sortedByDescending { it.second }
            val best = ranked.firstOrNull()
            val runnerUp = ranked.getOrNull(1)?.second ?: 0.0
            return best?.takeIf { (candidate, overlap) ->
                val clear = runnerUp < overlap * MaxRunnerUpShare
                val enough = overlap >= candidate.second.seconds * MinPassShare
                val window = exact || overlap >= seconds * MinWindowShare
                clear && enough && window
            }?.first
        }

        /** Require coverage in both directions. A broad cue window can span two short turns. */
        private fun coverage(pass: TakeawayPass, end: Double, seconds: Double): Double {
            val a = pass.entryTime
            val b = pass.exitTime
            if (a == null || b == null || b <= a) return 0.0
            return min(b, end) - max(a, end - seconds)
        }
    }
}
