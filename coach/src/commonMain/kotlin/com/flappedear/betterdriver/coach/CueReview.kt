package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.RecorderEvent
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One spoken cue and, for a corner cue, the pass right after it ([result], logged at [resultMicros]); null
 * until the corner was driven again. [pedals] is the time between the pedals on that pass, for a
 * brake-to-throttle cue whose session was measured ([measured], FBBD-556); the events alone never have it.
 */
data class ReviewedCue(
    val cue: Cue,
    val result: CoachEvents.Result?,
    val resultMicros: Long? = null,
    val pedals: PedalGap? = null,
) {
    /**
     * Whether the driver did what the cue asked (FBBD-530); null without a pass after it, and for a cue
     * that asks for nothing (a lap time, a praise). As logged, or for a session from before FBBD-532
     * read from its passes: done as [CoachEvents.Result.improved] says, else not done only where the
     * passes show it, so a missing channel is no failure.
     */
    val move: Move?
        get() {
            val r = result?.takeIf { cue.kind == CueKind.Corner }
            val asked = cue.asked
            val parts = asked.map(::partMove)
            val aboutPedals = asked.any { it is Advice.BrakeToThrottle }
            return when {
                r == null -> null
                // Earlier builds graded the pedal interval by pickup distance, even in logs with
                // move=done or move=not_done. Here each part is judged by its own measure instead.
                r.move != null && !aboutPedals -> r.move
                Move.NotDone in parts -> Move.NotDone
                parts.isEmpty() || Move.NoData in parts -> Move.NoData
                else -> if (aboutPedals || r.improved) Move.Done else Move.NotDone
            }
        }

    /** Whether part [ask] of the cue was done, by the logged passes; [Move.NoData] when they do not tell. */
    internal fun partMove(ask: Advice): Move {
        val r = result
        val before = cue.before
        return when {
            r == null || before == null -> Move.NoData
            // By the time between the pedals alone, never by where the throttle came back (FBBD-556).
            ask is Advice.BrakeToThrottle -> pedals?.move ?: Move.NoData
            r.improved -> Move.Done
            // The gear is logged, not worked out: the passes carry no engine speed (FBBD-556).
            ask is Advice.Gear -> r.gear?.let { if (it <= ask.gear) Move.Done else Move.NotDone } ?: Move.NoData
            else -> moveOf(ask, before, r.after)
        }
    }

    /** The time gained against the pass the cue was said from, positive when quicker; null without a pass after it. */
    val gainMicros: Long? get() = result?.takeIf { cue.kind == CueKind.Corner }?.gainMicros

    /** The time gained against the cue's target, positive when quicker; null without one or a pass after it. */
    val toTargetMicros: Long?
        get() = result?.takeIf { cue.kind == CueKind.Corner }?.let { r ->
            cue.target?.let { it.timeMicros - r.after.timeMicros }
        }

    /**
     * Whether both the pass and the target were measured well enough to say the target was beaten, as the
     * live coach judged it. In a session from before that was logged, by the confidence of the pass and of
     * the cue, which the target's own doubts lower.
     */
    internal val comparable: Boolean
        get() = result?.let { it.confidence.precise && (it.comparable ?: cue.confidence.precise) } == true

    /** The target beaten, on a comparison to be trusted; null without one. */
    internal val beatTarget: Boolean?
        get() = toTargetMicros?.takeIf { comparable }?.let { TimeVerdict.of(it) == TimeVerdict.Faster }
}

/**
 * What the coach said in one session and what followed (FBBD-28, FBBD-99), read back from the
 * session's coach events. [problems] counts cues that could not be said (too late, or no voice).
 */
data class CueReview(val cues: List<ReviewedCue>, val problems: Int) {
    /** Corner cues known to be done or not ([ReviewedCue.move]): one the next pass cannot tell about is not counted. */
    val judged: Int get() = cues.count { it.move == Move.Done || it.move == Move.NotDone }
    val done: Int get() = cues.count { it.move == Move.Done }

    /**
     * What was done and what it gave, apart (FBBD-530): "12 cues · 4 of 7 done · 5 of 8 corners faster ·
     * 2 of 8 beat the target"; "No cues" when the coach said nothing. A time counts as faster from
     * [MinLossMicros], and against the target only where that comparison can be trusted. In the
     * language the cues were said in (FBBD-245).
     */
    val summary: String
        get() {
            val words = ReviewWords.of(cues.firstOrNull()?.cue?.language ?: CoachLanguage.English)
            if (cues.isEmpty()) return words.noCues
            val gains = cues.mapNotNull { it.gainMicros }
            val faster = gains.count { TimeVerdict.of(it) == TimeVerdict.Faster }
            val toTarget = cues.mapNotNull { it.beatTarget }
            return listOfNotNull(
                words.cues(cues.size),
                if (judged > 0) words.done(done, judged) else null,
                if (gains.isNotEmpty()) words.faster(faster, gains.size) else null,
                if (toTarget.isNotEmpty()) words.beatTarget(toTarget.count { it }, toTarget.size) else null,
            ).joinToString(" · ")
        }

    companion object {
        /**
         * The review of a session's [events]; events other than the coach's are ignored. A restarted
         * coach process numbers its cues from 1 again, so a result belongs to the latest cue with its
         * number before it, not to any cue with that number. A cue that was not said (too late or no
         * voice) ends its number too, so its result is dropped; coach errors are not counted as cues.
         */
        fun of(events: List<RecorderEvent>): CueReview {
            val cues = mutableListOf<ReviewedCue>()
            val latest = HashMap<Int, Int>()
            var unsaid = 0
            for (e in events.sortedBy { it.tMicros }) {
                when (e.kind) {
                    // The out-lap plan (UI-174 A) and a moved focus (FBBD-505) are no corner cues: no pass to review.
                    CoachEvents.CUE -> CoachEvents.parseCue(e.tMicros, e.text)
                        ?.takeIf { it.kind != CueKind.Plan && it.kind != CueKind.Refocus }
                        ?.let {
                            latest[it.seq] = cues.size
                            cues += ReviewedCue(it, null)
                        }
                    CoachEvents.RESULT -> CoachEvents.parseResult(e.text)?.let { r ->
                        val i = latest.remove(r.seq) ?: return@let
                        cues[i] = cues[i].copy(result = r, resultMicros = e.tMicros)
                    }
                    CoachEvents.PROBLEM -> unsaidSeq(e.text)?.let {
                        latest.remove(it)
                        unsaid++
                    }
                }
            }
            return CueReview(cues, unsaid)
        }

        /**
         * How many cues the coach logged in a session's [events], as the session list counts them to
         * offer the review (FBBD-99): every cue event, the out-lap plan's too.
         */
        fun count(events: List<RecorderEvent>): Int = events.count { it.kind == CoachEvents.CUE }

        /**
         * The cue number of a "late seq=…", "no voice seq=…" or "cut off seq=…" (FBBD-416) problem; null
         * for any other problem.
         */
        internal fun unsaidSeq(text: String): Int? {
            val rest = UnsaidPrefixes.firstOrNull { text.startsWith(it) }?.let { text.removePrefix(it) }
            return rest?.substringBefore(' ')?.removePrefix("seq=")?.toIntOrNull()
        }

        private val UnsaidPrefixes = listOf("late ", "no voice ", "cut off ")
    }
}

/**
 * What a corner cue led to, in words for the review: what the driver changed and how far from the best
 * pass that left him; its time is apart ([times], FBBD-530). Numbers (metres, km/h) only when the cue
 * and the pass after it are both High confidence (FBBD-177); otherwise the same sentence without
 * them. A cue that said its target (FBBD-242) is reviewed by it: "Braked at 108 m, 8 m later than
 * before" or "Apex 58 km/h, 3 more than before". Null for a lap-time cue or before the next pass. A
 * praise (FBBD-243) says how much faster the corner was than the pass it beat. In the language the
 * cue was said in (FBBD-245).
 */
fun ReviewedCue.outcome(): String? {
    val words = ReviewWords.of(cue.language)
    return if (cue.kind == CueKind.Praise) cue.praiseOutcome(words) else cornerOutcome(words)
}

@Suppress("ReturnCount", "CyclomaticComplexMethod") // One reading for each kind of advice.
private fun ReviewedCue.cornerOutcome(words: ReviewWords): String? {
    val r = result
    val before = cue.before
    if (r == null || before == null) return null
    val precise = cue.confidence.precise && r.confidence.precise
    val target = cue.target
    val advice = cue.advice
    // Two in one cue (FBBD-307), and all but the brake and the apex speed, each by its own measure
    // (FBBD-556); an advice this build does not know has none.
    val entry = advice is Advice.BrakeLater || advice is Advice.BrakeEarlier || advice is Advice.CarrySpeed
    if (cue.also != null || !entry) {
        return cue.asked.takeIf { it.isNotEmpty() }?.joinToString(" · ") { partChange(it, before, r, precise, words) }
    }
    val anchor = advice.brakeAnchor(before)
    return when {
        precise && advice is Advice.CarrySpeed && advice.goalKmh != null ->
            words.apex(r.after.minKmh.roundToInt()) + moved(r.after.minKmh - before.minKmh, NearKmh, false, words)
        precise && anchor != null ->
            words.brakedAt((anchor - r.after.brakeAt).roundToInt()) +
                moved(r.after.brakeAt - before.brakeAt, NearMeters, true, words)
        advice is Advice.CarrySpeed ->
            speedChange(r.after.minKmh - before.minKmh, target?.let { it.minKmh - r.after.minKmh }, precise, words)
        else ->
            brakeChange(r.after.brakeAt - before.brakeAt, target?.let { it.brakeAt - r.after.brakeAt }, precise, words)
    }
}

/**
 * One part of a cue by its own measure: the gear ("In second gear, third before") and the throttle
 * after the brake in their own sentences (FBBD-556), another as the coach line showed it (UI-173 A,
 * "Throttle 4 m earlier"), or its words where there is no number. With whether it was done, unless the
 * card's verdict says it or it already reads "no data".
 */
private fun ReviewedCue.partChange(
    ask: Advice,
    before: CornerPass,
    r: CoachEvents.Result,
    precise: Boolean,
    words: ReviewWords,
): String {
    val by = movedBy(ask, before, r.after)
    val own = when (ask) {
        // An old session logged only that he was in the gear, or a lower one.
        is Advice.Gear ->
            if (r.gear == null && r.improved) words.gearAtMost(ask.gear) else words.gear(r.gear, r.gearBefore)
        is Advice.BrakeToThrottle -> pedalChange(by, precise, words)
        else -> null
    }
    val change = own ?: PhraseBook.of(cue.language).change(Moved(ask, by?.takeIf { precise }))
    val move = partMove(ask)
    val told = if (own != null) cue.also == null || move == Move.NoData else cue.also == null && by != null && precise
    return if (told) change else "$change: ${words.move(move).lowercase()}"
}

/**
 * "0.12 s between the pedals, 1.10 s before", as measured after the session ([ReviewedCue.pedals]). The
 * seconds are the pedals' own times, so they are said whatever the positions' confidence. Where they were
 * not measured, "Back on throttle 11 m earlier than before, time between the pedals not measured", [by]
 * metres: they do not give the time the cue is about, so never seconds, and never that it was done.
 */
private fun ReviewedCue.pedalChange(by: Double?, precise: Boolean, words: ReviewWords): String {
    val m = by?.roundToInt()
    return when {
        pedals != null -> words.pedalGap(pedals.seconds, pedals.beforeSeconds)
        m != null -> words.backOnThrottle(direction(m, NearMeters), abs(m).takeIf { precise })
        else -> words.throttleUnknown
    }
}

/**
 * How far a corner cue could be trusted (FBBD-177), for the review: "High confidence", or for one
 * said without its number why, as "Medium confidence: positions far apart". Null for a lap-time cue.
 * In the language the cue was said in (FBBD-245).
 */
fun Cue.confidenceText(): String? {
    if (kind != CueKind.Corner) return null
    val words = ReviewWords.of(language)
    val label = words.confidence(confidence)
    // A doubt worked out when the cue was made (a gap's length) is in English; read it back by its code.
    val reasons = doubts.joinToString("; ") { if (language == CoachLanguage.English) it.text else words.doubt(it.code) }
    return if (doubts.isEmpty()) label else "$label: $reasons"
}

/** "8 m later than before", "3 more than before", or the same as before when under [near]; [m] for metres. */
private fun moved(by: Double, near: Int, m: Boolean, words: ReviewWords): String {
    val n = by.roundToInt()
    return if (abs(n) < near) words.same(m) else words.moved(n, m)
}

private const val NearMeters = 2
private const val NearKmh = 1
private const val MicrosPerSecond = 1_000_000.0

/** Null when [n] is under [near] either way ("the same"), else whether it is above. */
private fun direction(n: Int, near: Int): Boolean? = if (abs(n) < near) null else n > 0

/**
 * "Braked 9 m later, 4 m short of best", or without [precise] "Braked later, short of best"; [toBest]
 * is how much later the best pass braked.
 */
private fun brakeChange(moved: Double, toBest: Double?, precise: Boolean, words: ReviewWords): String {
    val m = moved.roundToInt()
    val first = words.braked(direction(m, NearMeters), abs(m).takeIf { precise })
    val gap = toBest?.roundToInt() ?: return first
    return "$first, " + words.toBestPoint(direction(gap, NearMeters), abs(gap).takeIf { precise })
}

/** "Minimum speed 3 km/h higher, 2 km/h under best", or without [precise] "Minimum speed higher, under best". */
private fun speedChange(moved: Double, toBest: Double?, precise: Boolean, words: ReviewWords): String {
    val v = moved.roundToInt()
    val first = words.minSpeed(direction(v, NearKmh), abs(v).takeIf { precise })
    val gap = toBest?.roundToInt() ?: return first
    return "$first, " + words.toBestSpeed(direction(gap, NearKmh), abs(gap).takeIf { precise })
}

/** "0.21 s faster than before the cue" or "0.30 s faster than your best until then" (FBBD-243). */
private fun Cue.praiseOutcome(words: ReviewWords): String? {
    val beaten = before
    val pass = praised
    val kind = praise
    return if (beaten == null || pass == null || kind == null) {
        null
    } else {
        words.faster((beaten.timeMicros - pass.timeMicros) / MicrosPerSecond, kind != Praise.BestYet)
    }
}
