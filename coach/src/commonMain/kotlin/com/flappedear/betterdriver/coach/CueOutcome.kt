package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.timing.gear.Gearbox
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.steeringAdvice

// What came of a corner cue (FBBD-532), each question on its own: did the driver move the way it asked,
// did the corner's time change against the pass it was said from, how does it compare with the target,
// and does the pass still show the problem the cue named. One answer never stands in for another: a cue
// carried out can cost time, and a corner driven the driver's own way can beat the target.
// [CueResult.improved] keeps its legacy log meaning, including the pickup distance for a pedal exercise.

/** Whether the driver moved the way a cue asked; [NoData] where a pass lacks the reading that tells. */
enum class Move(val code: String) {
    Done("done"),
    NotDone("not_done"),
    NoData("no_data"),
    ;

    companion object {
        fun parse(code: String?): Move? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The move that the voice and the live line may credit (FBBD-556). With no corner assessment the
 * legacy flag still describes the other cues, but a pickup distance cannot tell the pedal interval.
 */
internal val CueResult.liveMove: Move
    get() = outcome?.move ?: when {
        cue.asked.any { it is Advice.BrakeToThrottle } -> Move.NoData
        improved -> Move.Done
        else -> Move.NotDone
    }

/** One corner time against another: [Level] when closer than [MinLossMicros], the least the coach acts on. */
enum class TimeVerdict {
    Faster, Level, Slower, NoData;

    companion object {
        /** The verdict on [gainMicros], positive when quicker; [NoData] for null. */
        fun of(gainMicros: Long?): TimeVerdict = when {
            gainMicros == null -> NoData
            gainMicros >= MinLossMicros -> Faster
            gainMicros <= -MinLossMicros -> Slower
            else -> Level
        }
    }
}

/** Whether a pass still shows the problem a cue named ([problemAfter]). */
enum class Problem(val code: String) {
    Gone("gone"),
    Present("present"),
    NoData("no_data"),
    ;

    companion object {
        fun parse(code: String?): Problem? = entries.firstOrNull { it.code == code }
    }
}

/** One part of a cue ([Cue.asked]) after the next pass. */
data class AskOutcome(val advice: Advice, val move: Move, val problem: Problem)

/**
 * A corner cue after the next pass: its [parts], the time gained against the pass it was said from
 * ([gainMicros]) and against the target ([toTargetMicros], null without one), positive when quicker.
 * [reliable]: the pass and the target are both measured well enough to say the target was beaten.
 * For a cue that named a gear, [gear] is the one the pass was in at its slowest point and [gearBefore]
 * the one before the cue (FBBD-556), null where the engine speed does not tell.
 */
data class CueOutcome(
    val parts: List<AskOutcome>,
    val gainMicros: Long,
    val toTargetMicros: Long?,
    val reliable: Boolean,
    val gear: Int? = null,
    val gearBefore: Int? = null,
) {
    /** Every part done; not done as soon as one part is known not to be. */
    val move: Move
        get() = when {
            parts.any { it.move == Move.NotDone } -> Move.NotDone
            parts.isEmpty() || parts.any { it.move == Move.NoData } -> Move.NoData
            else -> Move.Done
        }

    /** Present as soon as one part's problem is. */
    val problem: Problem
        get() = when {
            parts.any { it.problem == Problem.Present } -> Problem.Present
            parts.isEmpty() || parts.any { it.problem == Problem.NoData } -> Problem.NoData
            else -> Problem.Gone
        }

    val beatTarget: Boolean get() = reliable && TimeVerdict.of(toTargetMicros) == TimeVerdict.Faster

    /** The target beaten without doing what was asked, and the problem gone: the driver's own way worked. */
    val ownWay: Boolean get() = beatTarget && move == Move.NotDone && problem == Problem.Gone
}

/** What came of [cue], said from [before], on the pass [after], itself trusted as far as [confidence]. */
@Suppress("LongParameterList") // The cue, its passes, and what reads them.
fun outcomeOf(
    cue: Cue,
    before: CornerPass,
    after: CornerPass,
    corner: Corner,
    confidence: Confidence,
    gearbox: Gearbox? = null,
): CueOutcome {
    val target = cue.target
    val asksGear = cue.asked.any { it is Advice.Gear }
    return CueOutcome(
        parts = cue.asked.map { a ->
            AskOutcome(
                a, moveOf(a, before, after, gearbox),
                target?.let { problemAfter(a, after, it, corner, gearbox) } ?: Problem.NoData,
            )
        },
        gainMicros = before.timeMicros - after.timeMicros,
        toTargetMicros = target?.let { it.timeMicros - after.timeMicros },
        reliable = confidence.precise && target != null && confidenceOf(passDoubts(target)).precise,
        gear = if (asksGear) gearOf(after, gearbox) else null,
        gearBefore = if (asksGear) gearOf(before, gearbox) else null,
    )
}

/** Whether [after] moved the way [ask] asked from [before] ([improved]), or that it cannot be told. */
fun moveOf(ask: Advice, before: CornerPass, after: CornerPass, gearbox: Gearbox? = null): Move = when {
    !(tells(ask, before, gearbox) || ask.readFromAfterAlone) || !tells(ask, after, gearbox) -> Move.NoData
    improved(ask, before, after, gearbox) -> Move.Done
    else -> Move.NotDone
}

/** The gear and a rear that stepped out are read on the pass alone, not as a change from the one before. */
private val Advice.readFromAfterAlone: Boolean
    get() = this is Advice.Gear || (this is Advice.Steer && what == SteerAdvice.Oversteer)

/** Whether [pass] has the reading [ask] is judged by: the pedal, the wheel, the gear, its place on the road. */
private fun tells(ask: Advice, pass: CornerPass, gearbox: Gearbox?): Boolean = when (ask) {
    is Advice.BrakeLater, is Advice.BrakeEarlier, is Advice.CarrySpeed -> true
    is Advice.Line -> pass.apexOffsetMeters != null && ask.turn != Turn.Straight
    is Advice.Throttle -> pass.pickupAt != null
    // Its measure is the time off both pedals, which a pass does not carry (FBBD-556): the throttle coming
    // back earlier does not tell, the brake may have been let off earlier still.
    is Advice.BrakeToThrottle -> false
    is Advice.Steer -> when (ask.what) {
        SteerAdvice.Less -> pass.steering?.pushDeg != null
        is SteerAdvice.OpenEarlier -> pass.steering?.unwindAt != null
        SteerAdvice.More, SteerAdvice.Smoother, SteerAdvice.Oversteer -> pass.steering != null
    }
    is Advice.Gear -> gearOf(pass, gearbox) != null
}

/** The gear [pass] was in at its slowest point; null without the engine speed, or between two gears. */
internal fun gearOf(pass: CornerPass, gearbox: Gearbox?): Int? =
    pass.apexRpm?.let { gearbox?.gearAt(it, pass.minKmh / KmhPerMps) }

/** The front slid, the rear stepped out, a corner in pieces: faults the wheel shows whatever the time. */
private val Advice.isFault: Boolean
    get() = this is Advice.Steer &&
        (what == SteerAdvice.Less || what == SteerAdvice.Oversteer || what == SteerAdvice.Smoother)

/**
 * Whether [after] still shows the problem [ask] named against [target]. A fault ([isFault]) is read on
 * the wheel itself, so a quicker pass with the front still sliding still has it. Any other advice names
 * time lost by driving differently from the target: gone once the pass loses none, or no longer that way.
 */
fun problemAfter(
    ask: Advice,
    after: CornerPass,
    target: CornerPass,
    corner: Corner,
    gearbox: Gearbox? = null,
): Problem {
    val a = after.steering
    val t = target.steering
    val present = when {
        !tells(ask, after, gearbox) -> null
        !ask.isFault -> after.timeMicros - target.timeMicros >= MinLossMicros &&
            stillNeedsCause(ask, after, target, corner, (ask as? Advice.Gear)?.gear, gearbox)
        a == null || t == null || !tells(ask, target, gearbox) -> null
        else -> steeringAdvice(a, t, null).any { it::class == (ask as Advice.Steer).what::class }
    }
    return when (present) {
        null -> Problem.NoData
        true -> Problem.Present
        false -> Problem.Gone
    }
}

/**
 * Advice one corner no longer needs (FBBD-532): after it, a pass beat the target and the problem was
 * gone. Kept with that pass, it stays unsaid while the corner is driven that way, and so does its
 * opposite ("throttle later", then "earlier" towards the target that way beat); another kind of advice
 * there is not touched. It is needed again when the latest pass has the problem against the pass that
 * settled it, or once the target is quicker than that pass. A fault is never settled: each pass shows
 * on its own whether it is back.
 */
internal class SettledAsks {
    private val settled = mutableListOf<Pair<Advice, CornerPass>>()

    /** What came of a cue here, on [after]: each of its parts is settled by it, or open again. */
    fun judge(outcome: CueOutcome, after: CornerPass) {
        for (p in outcome.parts) {
            settled.removeAll { sameMeasure(it.first, p.advice) }
            if (outcome.beatTarget && p.problem == Problem.Gone && !p.advice.isFault) settled += p.advice to after
        }
    }

    /** Whether [ask], from [last] towards [target], is settled. */
    fun holds(ask: Advice, last: CornerPass, target: CornerPass, corner: Corner, gearbox: Gearbox?): Boolean {
        val by = settled.firstOrNull { sameMeasure(it.first, ask) }?.second
        return by != null && by.timeMicros <= target.timeMicros && !isBack(ask, last, by, corner, gearbox)
    }

    /**
     * [recentAdvice] without what is settled. A brake point whose advice is settled is read as the
     * target's, so what else the pass does differently at the entry, its apex speed, can still be asked
     * for. Only the way the pass is off now counts: braking too deep since "later" was settled is new.
     */
    @Suppress("LongParameterList") // As recentAdvice.
    fun advice(
        usual: CornerPass,
        last: CornerPass,
        target: CornerPass,
        corner: Corner,
        plannedGear: Int?,
        gearbox: Gearbox?,
    ): List<Advice> {
        val entry = advise(usual, target, corner)
        val brake = entry != null && entry.isBrakePoint && holds(entry, last, target, corner, gearbox)
        val l = if (brake) last.copy(brakeAt = target.brakeAt) else last
        val u = if (usual === last) l else if (brake) usual.copy(brakeAt = target.brakeAt) else usual
        return recentAdvice(u, l, target, corner, plannedGear, gearbox) { !holds(it, last, target, corner, gearbox) }
    }

    /** Whether [a] and [b] are about the same thing, whichever way they ask to move it. */
    private fun sameMeasure(a: Advice, b: Advice) = when {
        a.isBrakePoint -> b.isBrakePoint
        a is Advice.Steer && b is Advice.Steer -> a.what::class == b.what::class
        else -> a::class == b::class
    }

    private val Advice.isBrakePoint get() = this is Advice.BrakeLater || this is Advice.BrakeEarlier

    private fun isBack(ask: Advice, last: CornerPass, by: CornerPass, corner: Corner, gearbox: Gearbox?) =
        // Against the gear that pass was in, not the plan's.
        if (ask is Advice.Gear) targetGear(last, by, gearbox) != null else stillNeeds(ask, last, by, corner)
}

private const val KmhPerMps = 3.6
