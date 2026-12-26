package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.analysis.focus.scaledThreshold
import com.flappedear.betterdriver.analysis.focus.speedToExplain
import com.flappedear.betterdriver.timing.gear.Gearbox
import com.flappedear.betterdriver.timing.live.Lap
import com.flappedear.betterdriver.timing.live.LapEvent
import com.flappedear.betterdriver.timing.live.LapKind
import com.flappedear.betterdriver.timing.steering.improvedSteering
import com.flappedear.betterdriver.timing.track.Track
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** A pass at least this much slower than the target over the corner window is worth a cue. */
const val MinLossMicros = 50_000L

/** Braking points closer than this to the target's are the same. */
const val BrakeToleranceMeters = 8.0

/** Minimum speeds closer than this to the target's are the same, whatever the pass lost. */
const val SpeedToleranceKmh = 3.0

/**
 * One pass's minimum speed repeats to this (FBBD-540): a pass that lost little is asked for a speed
 * difference down to it, by the threshold the lap analysis uses ([speedTolerance]).
 */
const val LiveSpeedFloorKmh = 2.0

/** Never ask for more than this much later braking in one cue. */
const val MaxBrakeLaterMeters = 20.0

/** Never ask for more than this much more apex speed in one cue. */
const val MaxCarryKmh = 10.0

/** Corners with cues at [Verbosity.Focus]. */
const val FocusCorners = 3

/** How much sooner the throttle must come after the brake for the exercise to count as better (FBBD-418). */
const val ExercisePickupMeters = 10

/** Time from deciding to speak to the start of the sound, before any audio delay setting. */
const val DefaultLatencyMicros = 300_000L

/** Timed laps before corner cues when the track was driven earlier the same day (FBBD-190): a warm-up lap. */
const val WarmUpLaps = 1

/**
 * A cue starts at most this long before it must have ended, so it is still fresh at the corner. One
 * second more than the 1.5 s before (FBBD-47): text-to-speech takes up to about 0.3 s to start a phrase
 * with numbers in it, and Arek accepted that delay on 2026-10-20 as long as the cue starts a second sooner.
 */
private const val LeadMicros = 2_500_000L

/** A cue that would end less than this before the braking zone is not spoken at all. */
private const val MarginMicros = 300_000L

/** After a corner's apex the car is on the straight once it is this far past it. */
private const val ClearOfCornerMeters = 30.0

/** The car is braking when it slows faster than this. */
private const val BrakingMps2 = 2.5

/** Deceleration is measured over this long. */
private const val DecelWindowMicros = 400_000L

/** The car's acceleration on a straight is measured over this long, so speed noise averages out. */
private const val AccelWindowMicros = 1_000_000L

/** Acceleration measured over less than this is not used. */
private const val MinAccelSpanMicros = 500_000L

/**
 * More than 1 g of speed gain on a straight is noise. Set above what fast road cars reach, so a real
 * gain is never capped and the cue never ends late for it.
 */
private const val MaxAccelMps2 = 10.0

/**
 * The car has left the straight a phrase was said on once its speed fell this much from its highest
 * since (a braking zone), as the drive check coach.per_straight judges one straight.
 */
private const val StraightDropKmh = 15.0

/** Below this speed (pit lane, spin) no cue is spoken. */
private const val MinCueSpeedKmh = 20.0

/** A lap time not spoken this long after the line is dropped. */
private const val LapCueExpiryMicros = 20_000_000L

/** A praise not said this long after its corner is dropped (FBBD-243). */
private const val PraiseExpiryMicros = 15_000_000L

/** A lap's time is said with the corner it lost most in only when that corner lost this much (FBBD-504). */
private const val LostInMicros = 100_000L

/** The share of a lap's gap to the best lap that one corner must explain to be named (FBBD-527). */
private const val LostInShare = 0.5

private const val MicrosPerMilli = 1_000L

/** [CornerBook.cuedOnLap] of a corner not cued yet: far enough below any lap that it is always rested. */
private const val NeverCued = Int.MIN_VALUE / 2

/** Losses kept per corner for picking focus corners. */
private const val LossHistory = 3

/** A cue's target has been driven this many times at least (FBBD-177): never a time seen once. */
const val ConfirmingPasses = 2

internal const val MetresStep = 5
private const val KmhPerMps = 3.6
private const val MicrosPerSecond = 1_000_000.0

/** What one fix caused: cues to speak now, results of earlier cues and corner cues held back ([skipped]). */
data class CoachUpdate(val cues: List<Cue>, val results: List<CueResult>, val skipped: List<CueSkip> = emptyList()) {
    companion object {
        val None = CoachUpdate(emptyList(), emptyList())
    }
}

/**
 * A corner cue the coach had advice for but did not say (FBBD-414): its evidence is Low, e.g. the
 * time to gain is within the corner's usual pass-to-pass spread. Logged so a drive log shows why a
 * focus corner stayed quiet.
 */
data class CueSkip(
    val tMicros: Long,
    val lap: Int,
    val corner: Int,
    val turn: Int?,
    val cornerId: String?,
    val doubts: List<CueDoubt>,
)

/**
 * Per-corner state of one session (FBBD-97): each corner's target (the fastest pass so far), its last
 * pass, recent losses against the target, and the lap it was last cued on. [chosen] are the corners
 * of the session focus (FBBD-20) and those the driver picked in the lap analysis (FBBD-148).
 * [stoppedBefore] has, for each corner the lap that set the corners came to from a stop, where it
 * stopped (FBBD-202).
 *
 * Cues aim at the [confirmed] target (FBBD-177): the second fastest pass, so what they ask for has
 * been done on two laps at least; a corner improved on one lap only gets no cue for it. Where the
 * line plan has a target ([aims], FBBD-307) the cues aim at it instead, so the coach asks for what the
 * Map tab shows, until two passes of this session beat it. Passes too weak to coach from
 * ([unusable]) are never targets.
 */
@Suppress("TooManyFunctions")
internal class CornerBook(
    val map: CornerMap,
    initialTargets: List<CornerPass>,
    val chosen: Chosen,
    private val stoppedBefore: List<Double?> = emptyList(),
    aims: List<CornerPass> = emptyList(),
) {
    private val n = map.corners.size
    private val fastest = Array(n) { mutableListOf<CornerPass>() }
    val targets = arrayOfNulls<CornerPass>(n)
    val lastPass = arrayOfNulls<CornerPass>(n)
    /** Each corner's last pass at race pace: not one driven after lifting off to cool down ([InLap]). */
    val lastAtPace = arrayOfNulls<CornerPass>(n)
    /** Each corner's latest [RecentPasses] passes at race pace strong enough to coach from, oldest first (FBBD-410). */
    private val recent = Array(n) { ArrayDeque<CornerPass>() }
    /** Each corner's recent losses against its target, oldest first. */
    val losses = Array(n) { ArrayDeque<Long>() }
    val cuedOnLap = IntArray(n) { NeverCued }
    private val aim = arrayOfNulls<CornerPass>(n)

    /** Each corner's advice that a pass quicker than its target settled (FBBD-532). */
    private val settled = Array(n) { SettledAsks() }

    /** What came of the cue at corner [i], on [after] (FBBD-532). */
    fun judge(i: Int, outcome: CueOutcome, after: CornerPass) = settled[i].judge(outcome, after)

    /** Whether [ask] at [corner] is settled, driven as in [last] (FBBD-532). */
    fun isSettled(ask: Advice, last: CornerPass, target: CornerPass, corner: Corner, gearbox: Gearbox?): Boolean =
        settled[corner.number - 1].holds(ask, last, target, corner, gearbox)

    /** What to ask for at [corner] from the [usual] pass and the [last] one ([recentAdvice]), less what is settled. */
    fun advice(
        corner: Corner,
        usual: CornerPass,
        last: CornerPass,
        target: CornerPass,
        gearbox: Gearbox?,
    ): List<Advice> = (corner.number - 1).let { i ->
        settled[i].advice(usual, last, target, corner, plannedGear(i), gearbox)
    }

    /** The line plan's gear at corner [i]'s slowest point (FBBD-326), from its [aim]. */
    fun plannedGear(i: Int): Int? = aim.getOrNull(i)?.plannedGear
    /** Each corner's two fastest passes of this session that beat its [aim]. */
    private val beaten = Array(n) { mutableListOf<CornerPass>() }

    /** Each corner's usable passes, earlier sessions' targets and this session's timed laps, for [ideal] (FBBD-505). */
    private val history = Array(n) { ArrayDeque<CornerPass>() }

    /** Each corner's pass on a faster driver's lap (FBBD-505), as a target ([asRival]); null for none. */
    private val rival = arrayOfNulls<CornerPass>(n)

    /** The lap each corner's cue was last worked out on (FBBD-505), so a lap counts once. */
    private val judgedOnLap = IntArray(n) { NeverCued }

    /** Each corner's laps in a row its own target gave no cue (FBBD-505). */
    private val ownQuiet = IntArray(n)

    /** Each corner's laps in a row with no cue at all (FBBD-505). */
    private val quiet = IntArray(n)

    /** The last lap a focus corner rests through (FBBD-505); [NeverCued] when it does not rest. */
    private val restsUntil = IntArray(n) { NeverCued }

    init {
        initialTargets.forEach { t -> if (t.corner in 1..n) consider(t) }
        initialTargets.forEach { t -> if (t.corner in 1..n) remember(t) }
        aims.forEach { a -> if (a.corner in 1..n && !a.unusable()) aim[a.corner - 1] = a }
    }

    /** [p] is one of the corner's two fastest passes if it is faster than one of them. */
    private fun consider(p: CornerPass) {
        if (p.unusable()) return
        val i = p.corner - 1
        val best = fastest[i]
        best += p
        best.sortBy { it.timeMicros }
        while (best.size > ConfirmingPasses) best.removeAt(best.lastIndex)
        targets[i] = best.first()
    }

    /**
     * The cue's target at corner [i]: the line plan's, until this session beat it twice; without one,
     * the fastest time seen on two passes at least.
     */
    fun confirmed(i: Int): CornerPass? = aim[i]?.let { a -> beaten[i].getOrNull(ConfirmingPasses - 1) ?: a }
        ?: fastest[i].getOrNull(ConfirmingPasses - 1)


    /** [pass] is the corner's latest; [cruising] when driven after lifting off to cool down. */
    fun onPass(pass: CornerPass, cruising: Boolean) {
        val i = pass.corner - 1
        lastPass[i] = pass
        if (cruising) return
        lastAtPace[i] = pass
        if (!pass.unusable()) {
            recent[i].addLast(pass)
            while (recent[i].size > RecentPasses) recent[i].removeFirst()
        }
        targets[i]?.takeUnless { pass.unusable() }?.let { t ->
            losses[i].addLast(pass.timeMicros - t.timeMicros)
            while (losses[i].size > LossHistory) losses[i].removeFirst()
        }
    }

    /** [p] is one of its corner's passes for the theoretical best (FBBD-505), when usable. */
    private fun remember(p: CornerPass) {
        if (p.unusable()) return
        val h = history[p.corner - 1]
        h.addLast(p)
        while (h.size > IdealHistory) h.removeFirst()
    }

    /** The theoretical best of corner [i] (FBBD-505): [idealPass] of its passes; null when there is none. */
    fun ideal(i: Int): CornerPass? = idealPass(history[i])

    /** Corner [i]'s pass on the faster driver's lap (FBBD-505); null without one. */
    fun rival(i: Int): CornerPass? = rival[i]

    /** [passes] of a faster driver's lap are the rival targets (FBBD-505), each where usable. */
    fun setRival(passes: List<CornerPass>) {
        passes.forEach { p -> if (p.corner in 1..n && !p.unusable()) rival[p.corner - 1] = asRival(p) }
    }

    /**
     * The time corner [i]'s last pass at race pace lost against the fastest of its targets (FBBD-505):
     * its fastest pass, its theoretical best and the rival's pass; null without a pass or a target.
     */
    private fun toFind(i: Int): Long? {
        val last = lastAtPace[i]?.takeUnless { it.unusable() }
        val best = listOfNotNull(targets[i], ideal(i), rival[i]).minOfOrNull { it.timeMicros }
        return if (last == null || best == null) null else last.timeMicros - best
    }

    /** Whether corner [i]'s own target gave no cue on its last [PlateauLaps] laps (FBBD-505). */
    fun plateaued(i: Int): Boolean = ownQuiet[i] >= PlateauLaps

    /**
     * Corner [i]'s cue on [lap] was worked out (FBBD-505): [own] when its own target gave one, [cued]
     * when any target did. Each lap counts once.
     */
    fun judged(i: Int, lap: Int, own: Boolean, cued: Boolean) {
        if (judgedOnLap[i] == lap) return
        judgedOnLap[i] = lap
        ownQuiet[i] = if (own) 0 else ownQuiet[i] + 1
        quiet[i] = if (cued) 0 else quiet[i] + 1
    }

    /**
     * [lap] is done (FBBD-505): resting corners whose rest is over come back, and focus corners with
     * no cue on their last [StaleLaps] laps rest for [RestLaps] laps. Gives the corners that came into
     * the focus for them, in focus order, and those that rest now; both empty when none rests now, or
     * with an exercise (FBBD-418).
     */
    fun rotate(lap: Int): Pair<List<Int>, List<Int>> {
        if (chosen.only) return emptyList<Int>() to emptyList()
        for (i in 0 until n) {
            if (restsUntil[i] != NeverCued && restsUntil[i] <= lap) restsUntil[i] = NeverCued
        }
        val before = focus()
        val tired = before.filter { quiet[it - 1] >= StaleLaps }
        for (c in tired) {
            restsUntil[c - 1] = lap + RestLaps
            quiet[c - 1] = 0
            ownQuiet[c - 1] = 0
        }
        return (if (tired.isEmpty()) emptyList() else focus().filter { it !in before }) to tired
    }

    /** A timed lap's passes become targets where they are faster. */
    fun onTimedLap(passes: List<CornerPass>) {
        passes.forEach(::consider)
        passes.forEach(::remember)
        // Those that beat the corner's aim count towards a new one.
        for (p in passes) {
            val a = aim.getOrNull(p.corner - 1)
            if (a == null || p.unusable() || p.timeMicros >= a.timeMicros) continue
            val best = beaten[p.corner - 1]
            best += p
            best.sortBy { it.timeMicros }
            while (best.size > ConfirmingPasses) best.removeAt(best.lastIndex)
        }
    }

    val picked: Set<Int> get() = chosen.picked

    /**
     * What a cue at corner [i] towards [target] measures from (FBBD-410): the usual pass ([typicalPass])
     * of its latest passes at race pace up to [last] that lost time against the target, none more than
     * [RecentPasses] laps before [last]. Passes as fast as the target are left out: the target's own
     * passes would make the usual pass the target itself. A [last] too weak to coach from stays itself.
     */
    fun usual(i: Int, last: CornerPass, target: CornerPass): CornerPass {
        if (last.unusable() || recent[i].lastOrNull() !== last) return last
        val since = last.lap - RecentPasses
        return typicalPass(recent[i].filter { it === last || (it.lap >= since && it.timeMicros > target.timeMicros) })
    }

    /**
     * The corners with cues at [Verbosity.Focus], at most [FocusCorners]: the session focus's primary
     * corner first (FBBD-20), then the picked corners (the ones losing the most, when more are picked),
     * then the session focus's secondary corners in order, then the corners losing the most time
     * against their targets over the last few passes. A resting corner (FBBD-505, [rotate]) is left
     * out; while one rests, the places left go to the corners with the most time to find ([toFind]).
     */
    fun focus(): Set<Int> {
        if (chosen.only) return chosen.primary.take(1).toSet()
        val loss = losses.map { it.takeIf { l -> l.isNotEmpty() }?.average() }
        // A corner resting after laps with nothing to say (FBBD-505) leaves its place to the next one.
        val resting = (1..n).filter { restsUntil[it - 1] != NeverCued }.toSet()
        val byLoss = chosen.picked.sortedByDescending { loss[it - 1] ?: Double.NEGATIVE_INFINITY }
        val first = (chosen.primary + byLoss + chosen.secondary).distinct().filter { it !in resting }.take(FocusCorners)
        // While corners rest (FBBD-505), the next ones take their places by the time still to find against
        // the fastest of their targets, own, theoretical best or rival: only those with some to find.
        val losing = if (resting.isEmpty()) {
            loss.indices
                .filter { i -> (loss[i] ?: 0.0) >= MinLossMicros && i + 1 !in first }
                .sortedByDescending { loss[it] }
        } else {
            val toFind = (0 until n).map(::toFind)
            toFind.indices
                .filter { i -> (toFind[i] ?: 0L) >= MinLossMicros && i + 1 !in first && i + 1 !in resting }
                .sortedByDescending { toFind[it] }
        }.map { it + 1 }
        return (first + losing).take(FocusCorners).toSet()
    }

    /** The first corner whose braking zone is still ahead. */
    fun next(along: Double): Corner? = map.corners.firstOrNull { zoneStart(it) > along }

    /** Whether [along] is on a straight: clear of the last corner, before the next braking zone. */
    fun onStraight(along: Double): Boolean {
        val next = next(along)
        val previous = if (next == null) map.corners.lastOrNull() else map.corners.getOrNull(next.number - 2)
        return previous == null || along >= zoneEnd(previous) + ClearOfCornerMeters
    }

    /**
     * Where the car came to [c] from a stop on the lap that set the corners, until a lap of this
     * session has passed it: where it brakes for it at speed is not known yet (FBBD-202).
     */
    private fun unknownFrom(c: Corner): Double? = stoppedBefore.getOrNull(c.number - 1)
        ?.takeIf { lastPass[c.number - 1] == null }

    /**
     * Where braking for [c] may start: the earliest of the reference, the target and the last pass.
     * For a corner not yet known at speed, anywhere after the stop before it.
     */
    fun zoneStart(c: Corner): Double {
        val i = c.number - 1
        return unknownFrom(c)
            ?: minOf(c.brakeAt, targets[i]?.brakeAt ?: c.brakeAt, lastPass[i]?.brakeAt ?: c.brakeAt)
    }

    /**
     * Where braking for [c] ends: the latest apex of the reference, the target and the last pass.
     * For a corner not yet known at speed, the end of its measuring window.
     */
    fun zoneEnd(c: Corner): Double {
        val i = c.number - 1
        return if (unknownFrom(c) != null) {
            map.windows[i].endInclusive
        } else {
            maxOf(c.apexAt, targets[i]?.apexAt ?: c.apexAt, lastPass[i]?.apexAt ?: c.apexAt)
        }
    }
}

/**
 * Praise waiting for the straight after its corner (FBBD-243): at most one is pending, a newer one
 * replaces it, and at most one is said per lap. A praise not said within [PraiseExpiryMicros] is dropped.
 * "Best yet" is said at most once per corner in a stint (FBBD-504): until the car ends a lap in the pits.
 */
private class PraiseQueue {
    private var waiting: Cue? = null
    private var praisedLap = NeverCued

    /** The corners said "best yet" in this stint, by number. */
    private val bestYet = mutableSetOf<Int>()

    /** Whether a praise was said for a pass on [lap]. */
    fun praised(lap: Int) = lap == praisedLap

    /** Whether corner [corner] was said "best yet" in this stint. */
    fun bestYetSaid(corner: Int) = corner in bestYet

    /**
     * A lap ended: one that ended [inPits] or was [cooled] down takes its waiting praise with it, and
     * the pits start a new stint, where every corner may be said "best yet" again.
     */
    fun onLapDone(inPits: Boolean, cooled: Boolean) {
        if (inPits || cooled) waiting = null
        if (inPits) bestYet.clear()
    }

    /** [cue] has no seq yet; its time is when it was found. */
    fun offer(cue: Cue) {
        waiting = cue
    }

    fun clear() {
        waiting = null
    }

    /**
     * The praise to say at [now], or null: one waits, the voice is [free], and it is heard in full
     * ([need]) before the braking zone [timeToZone] away. One that can no longer fit is dropped; while
     * the car is too slow to tell ([timeToZone] null) it waits.
     */
    fun next(now: Long, timeToZone: Long?, free: Boolean, need: (Cue) -> Long): Cue? {
        waiting?.takeIf { now > it.tMicros + PraiseExpiryMicros }?.let { waiting = null }
        val cue = waiting
        val fits = cue != null && timeToZone != null && timeToZone >= need(cue)
        if (cue != null && timeToZone != null && !fits) waiting = null
        if (!fits || !free) return null
        waiting = null
        praisedLap = cue.lap
        if (cue.praise == Praise.BestYet) cue.corner?.let(bestYet::add)
        return cue
    }

    /** [cue] was never played: its lap may still be praised, and its corner said "best yet". */
    fun unsaid(cue: Cue) {
        if (praisedLap == cue.lap) praisedLap = NeverCued
        if (cue.praise == Praise.BestYet) cue.corner?.let(bestYet::remove)
    }
}

/**
 * The praise [pass] earns (FBBD-243), or null: “that worked” when the cue [result] is for moved the way
 * it asked and gained time, “faster your way” when it beat the target without that and the problem is
 * gone ([CueOutcome.ownWay], FBBD-532), else “best yet” when it beat the corner's fastest pass so far by
 * [MinLossMicros] and the corner was not said "best yet" in this stint yet ([bestYetSaid], FBBD-504).
 * Targets change only at the end of a timed lap, so the fastest pass here is still the
 * one from before this lap. A pass too weak to coach from, or driven cooling down, is never praised.
 */
@Suppress("LongParameterList") // The pass, what it is measured against, and how it is said.
private fun praiseFor(
    b: CornerBook,
    pass: CornerPass,
    result: CueResult?,
    now: Long,
    phrases: PhraseBook,
    bestYetSaid: (Int) -> Boolean,
): Cue? {
    val corner = b.map.corners.getOrNull(pass.corner - 1)
    val fastest = b.targets.getOrNull(pass.corner - 1)
    val worked = result != null && result.liveMove == Move.Done && result.gainMicros > 0
    val best = fastest != null && fastest !== pass && fastest.timeMicros - pass.timeMicros >= MinLossMicros &&
        !bestYetSaid(pass.corner)
    val kind = when {
        worked -> Praise.Worked
        result?.outcome?.ownWay == true -> Praise.OwnWay
        best -> Praise.BestYet
        else -> null
    }
    return if (corner == null || kind == null || pass.unusable()) {
        null
    } else {
        Cue(
            0, now, pass.lap, CueKind.Praise, phrases.praise(corner, kind), corner.number,
            before = if (kind == Praise.BestYet) fastest else result?.cue?.before,
            turn = corner.label, turnName = corner.name,
            cornerId = corner.cornerId, praise = kind, praised = pass,
        )
    }
}

/**
 * The corners of a [CornerMap] the coach works on first, by number: those of the session focus
 * (FBBD-20), [primary] and then [secondary] in order, and those the driver [picked] (FBBD-148).
 */
internal class Chosen(
    val primary: List<Int>,
    val picked: Set<Int>,
    val secondary: List<Int>,
    /** An exercise is picked (FBBD-418): the [primary] corner is the only one coached. */
    val only: Boolean = false,
)

/**
 * The first timed lap of a session without an earlier reference sets the corners, [identify]d on the
 * track's. Where that lap stopped (waiting past the line, a pit stop), the corner after the stop was
 * driven from a standstill: its braking zone on a lap at speed is not known yet (FBBD-202).
 */
private fun cornersFrom(
    traced: TracedLap,
    picked: (CornerMap) -> Chosen,
    identify: (CornerMap) -> CornerMap,
): CornerBook? {
    val trace = traced.trace
    val found = findCorners(trace)
    if (found.isEmpty()) return null
    val m = identify(CornerMap(trace, found))
    val stops = trace.along.indices.filter { trace.speedsKmh[it] < StopKmh }.map { trace.along[it] }
    val stoppedBefore = m.corners.mapIndexed { i, c ->
        val after = m.corners.getOrNull(i - 1)?.apexAt ?: 0.0
        stops.lastOrNull { it >= after && it <= c.brakeAt }
    }
    return CornerBook(m, bestPasses(m.passes(trace, traced.lap.number)), picked(m), stoppedBefore)
}

/**
 * When a phrase can be spoken (FBBD-97): the car's recent speeds, whether it is braking, and whether
 * a phrase started now is heard in full before a braking zone.
 */
private class SpeechTiming(
    private val settings: CoachSettings,
    private val latencyMicros: Long,
    private val phrases: PhraseBook,
) {
    private val speeds = ArrayDeque<Pair<Long, Double>>()
    private val gains = ArrayDeque<Pair<Long, Double>>()
    var kmh = 0.0
        private set
    var speakingUntil = Long.MIN_VALUE

    /** How old the latest fix was when it arrived ([CoachFix.ageMicros]): the car is that much further on. */
    var fixAgeMicros = 0L

    /** The output's own delay; changes when the output does (FBBD-255). */
    var audioDelayMillis = settings.audioDelayMillis

    /**
     * Whether the voice has finished the last phrase (FBBD-253). The estimate in [needMicros] is only an
     * estimate, and fixes that waited in a queue run the coach's clock ahead of the sound; a phrase
     * asked for while one is still playing cuts it off.
     */
    var voiceFree = true

    /** The highest speed since the last phrase was asked for; null once the car has braked since. */
    private var topSinceSaid: Double? = null

    /** Whether the car has braked since the last phrase, so it is on another straight. */
    val leftStraight get() = topSinceSaid == null

    fun onSpeed(t: Long, kmh: Double) {
        this.kmh = kmh
        topSinceSaid = topSinceSaid?.let { maxOf(it, kmh) }?.takeIf { it - kmh < StraightDropKmh }
        speeds.addLast(t to kmh)
        while (speeds.size > 1 && speeds.first().first < t - DecelWindowMicros) speeds.removeFirst()
        gains.addLast(t to kmh)
        while (gains.size > 1 && gains.first().first < t - AccelWindowMicros) gains.removeFirst()
    }

    /** How fast the car is gaining speed, m/s², from 0 (steady, slowing or not known) to [MaxAccelMps2]. */
    private fun accelMps2(): Double {
        val (t0, v0) = gains.firstOrNull() ?: return 0.0
        val (t1, v1) = gains.last()
        val span = t1 - t0
        val gain = (v1 - v0) / KmhPerMps / (span / MicrosPerSecond)
        return if (span < MinAccelSpanMicros) 0.0 else gain.coerceIn(0.0, MaxAccelMps2)
    }

    /**
     * From asking for [text] until it has been heard. The phrase's length is for the normal speech rate;
     * said faster or slower ([Speech.rate], FBBD-406) it takes that much less or more time. Both languages
     * use the same time per word: no measurement says Polish is slower yet (FBBD-406, unvalidated).
     */
    fun needMicros(text: String) = latencyMicros + audioDelayMillis * MicrosPerMilli + sayMicros(text)

    /** How long saying [text] takes at the set rate, without the latency and the output's delay. */
    fun sayMicros(text: String) = (phrases.durationMicros(text) / settings.speech.rate).toLong()

    /** Free to speak: not braking and nothing still being said. */
    fun free(now: Long): Boolean {
        if (!voiceFree || now < speakingUntil || speeds.size < 2) return voiceFree && now >= speakingUntil
        val (t0, v0) = speeds.first()
        val (t1, v1) = speeds.last()
        val dt = (t1 - t0) / MicrosPerSecond
        return !(dt > 0 && (v1 - v0) / KmhPerMps / dt < -BrakingMps2)
    }

    /**
     * Time until the car reaches [zoneStart], or null when it is too slow to tell: the shorter of the
     * time at its current speed, still gaining speed as it is now, and the reference lap's time between
     * the two points. Out of a corner the car is still accelerating, so its current speed alone would say
     * it arrives later than it does: on Jastrząb's short straights a cue ended at the braking zone
     * (FBBD-256). Keeping today's gain to the zone errs early, so a cue is shortened or dropped rather than
     * late. [along] is where the fix was taken, [fixAgeMicros] ago, so that much less time is left.
     */
    fun timeTo(path: LapTrace, along: Double, zoneStart: Double): Long? {
        if (kmh < MinCueSpeedKmh) return null
        val v = kmh / KmhPerMps
        val d = zoneStart - along
        val a = accelMps2()
        val atSpeed = (if (a > 0.0) (sqrt(v * v + 2 * a * d) - v) / a else d / v) * MicrosPerSecond
        val byReference = path.timeAt(zoneStart) - path.timeAt(along)
        return min(atSpeed, byReference).roundToLong() - fixAgeMicros
    }

    /** [cue] is being said from now: nothing else until it has been heard. Gives it with its language. */
    fun said(cue: Cue): Cue {
        speakingUntil = cue.tMicros + needMicros(cue.text)
        topSinceSaid = kmh
        return cue.copy(language = settings.language, sayMicros = sayMicros(cue.text))
    }

    /** [cue] was never played, so nothing is being said. */
    fun unsaid(cue: Cue) {
        if (speakingUntil == cue.tMicros + needMicros(cue.text)) {
            speakingUntil = Long.MIN_VALUE
            topSinceSaid = null
        }
    }
}

/**
 * The live coach (FBBD-27, FBBD-97). Feed it every fix of a recording at a saved track with a
 * start/finish line, in time order; it returns what to say and when.
 *
 * - **Reference.** Corners come from the [earlier] reference when it fits the track's lines, else
 *   from this session's first timed lap. Each corner's target is the second fastest pass so far, from
 *   earlier sessions and this one, so a cue only asks for what the driver has already done there on
 *   two laps at least (FBBD-177). A corner that first lap reached from a stop has no known braking
 *   zone until a lap has passed it, so nothing is said on the straight before it until then (FBBD-202).
 * - **Confidence** (FBBD-177). Each corner cue is graded from its evidence ([cueDoubts]): Low (a
 *   gap in the positions, a near stop, a gain within the corner's usual spread, FBBD-414) says
 *   nothing and is reported as [CueSkip], Medium says it without its number ("brake a little
 *   later"), High with it.
 * - **Learning.** No corner cue until [CoachSettings.learningLaps] timed laps of this session are done;
 *   when the [earlier] reference has a session driven [sameDay] (back out after a break in the pits,
 *   FBBD-190), at most [WarmUpLaps], since the corners and targets are known already.
 * - **One cue per straight.** On the straight before a corner the coach looks at the last lap's pass
 *   there (the lap before's, when the last lap passed it cooling down) and may give one cue: brake
 *   later, brake earlier, or carry more speed; where to be at the apex and where to go back on
 *   throttle (FBBD-307); at most two of them in one cue ([cornerAdvice], UI-170 B). What it asks for
 *   comes from the corner's usual pass of its last few losing passes ([typicalPass], FBBD-410), and only
 *   where the last pass still needs it too ([recentAdvice]): a one-off on the last lap asks for nothing,
 *   and the cue's result is judged against that usual pass. It is timed to end,
 *   after [CoachSettings.audioDelayMillis], before the braking zone; if the straight is too short it
 *   is skipped. A corner cued on one lap gets the next lap to try it before it is cued again. Advice
 *   after which the target was beaten and the problem gone is not said again while the corner is driven
 *   that way ([SettledAsks], FBBD-532).
 * - **Lap times** are spoken on the straight after the line, only when that straight has no corner cue:
 *   a new best as its time, any other lap as its gap to the best and, after the learning laps, the
 *   corner it lost most in against that corner's fastest pass ("plus 3 tenths, losing in Turn 8",
 *   FBBD-504).
 * - **Praise** (FBBD-243, UI-92 B, UI-93 C, UI-94 A, UI-95 A): with corner cues on and the learning laps
 *   done, a corner done better is praised on the straight after it, at most once per lap: “Turn 3, that
 *   worked” when the cue there moved the way it asked and gained time, “Turn 3, faster your way” when the
 *   target was beaten without that ([CueOutcome.ownWay], FBBD-532), else “Turn 3, best yet” when the
 *   pass beat the fastest one until then by [MinLossMicros], at most once per corner in a stint, until
 *   a lap ends in the pits (FBBD-504). A pass too weak to coach from is never
 *   praised. It is said only when it and that straight's corner cue both fit; when not, the cue wins.
 * - **In-lap** ([InLap], FBBD-202): no advice once the driver lifts off from race pace on a straight
 *   to cool down, to the end of that lap, only the time of the lap before; passes driven cooling down
 *   are never coached from nor measured as a cue's result. Nothing at all after a lap ends in the
 *   pit lane, whose time is not said.
 * - **Corner numbers** are the track's (FBBD-172): each braking corner is said by the number of the
 *   track corner it is in ([identifyCorners]), as the lap analysis numbers it.
 * - **Picked corners** ([picks], FBBD-148) are matched to the coach's corners by CornerId, or by
 *   position on a track without corner identities ([pickedCorners]).
 * - **Session focus** ([focus], FBBD-20): the corners the last analysed session at the track
 *   recommends working on, the primary first, matched like the picks. At [Verbosity.Focus] the
 *   primary takes the first focus place, the picks the next, then the secondary ones; cue timing is
 *   unchanged: one cue per straight, for the corner that follows it. [focusSeconds] is the line
 *   plan's time to find in each focus corner, by CornerId (FBBD-306).
 * - **Exercise** ([exercise], FBBD-418): with an exercise picked after the last session, [focus] is
 *   its corner alone and no other corner is cued, at any verbosity. A brake-to-throttle exercise is
 *   said as itself ("Turn 9, brake to throttle") once that corner was driven at pace, with no target
 *   pass; a focus exercise gets the corner's usual advice.
 * - **Plan** (UI-174 A): on the out-lap the coach says once which corners it works on ([speakPlan]).
 * - **Plateau** (FBBD-505): once a corner's own target gave no cue on [PlateauLaps] of its laps in a
 *   row, its cue aims at the corner's theoretical best ([idealPass]: the entry of one pass, the exit
 *   of another), and without one there at the [rival]'s pass: a faster driver's lap (an iRacing lap
 *   in Virtual BetterDriver), its steps capped as any cue's. Such a cue is logged with its source. At
 *   [Verbosity.Focus] a focus corner with no cue at all on [StaleLaps] of its laps in a row rests for
 *   [RestLaps] laps; the next corners by loss take its place, said once on the next straight that
 *   fits ("Now, Turn 8", [CueKind.Refocus]).
 *
 * Pure and single-threaded.
 */
@Suppress("LongParameterList", "TooManyFunctions") // What the coach knows at the start, and what it says.
class CueEngine(
    track: Track,
    private val settings: CoachSettings,
    earlier: CoachReference? = null,
    latencyMicros: Long = DefaultLatencyMicros,
    private val picks: List<CornerPick> = emptyList(),
    sameDay: Boolean = false,
    private val focus: List<CornerPick> = emptyList(),
    private val focusSeconds: Map<String, Double> = emptyMap(),
    private val exercise: ExerciseProposal? = null,
    private val rival: TracedLap? = null,
) {
    private val laps = LapCollector(track)
    private val phrases = PhraseBook.of(settings.language)
    private val speech = SpeechTiming(settings, latencyMicros, phrases)
    private val inLap = InLap()
    private val identity = track.identity

    /**
     * The audio output's own delay the cues allow for, from [CoachSettings.audioDelayMillis]; set anew
     * when the output changes during the session, such as a headset connected (FBBD-255).
     */
    var audioDelayMillis: Int
        get() = speech.audioDelayMillis
        set(value) {
            speech.audioDelayMillis = value.coerceIn(0, CoachSettings.MaxAudioDelayMillis)
        }
    private val picked: (CornerMap) -> Chosen = { m ->
        fun numbers(p: CornerPick) = pickedCorners(m, laps.frame, listOf(p), identity).sorted()
        Chosen(
            primary = focus.take(1).flatMap(::numbers),
            picked = pickedCorners(m, laps.frame, picks, identity),
            secondary = focus.drop(1).flatMap(::numbers),
            only = exercise != null,
        )
    }
    private var book: CornerBook? = earlier?.takeIf { it.fits(track) }?.let { r ->
        identified(r.map(), laps.frame, identity).let { m -> CornerBook(m, r.targets, picked(m), aims = r.aims) }
    }?.also(::withRival)

    /** [b] takes the [rival]'s passes on its corners as rival targets (FBBD-505). */
    private fun withRival(b: CornerBook) {
        rival?.let { r -> b.setRival(b.map.passes(r.trace, r.lap.number)) }
    }

    /** The corners that came into the focus for resting ones (FBBD-505), to say on the lap after; null when none. */
    private var refocus: List<Int>? = null

    /** The last time the focus moved (FBBD-505), for the drive log; null until it has. */
    var focusMove: FocusMove? = null
        private set

    /** Corners said as come into the focus (FBBD-505): each is said once a session. */
    private val refocused = mutableSetOf<Int>()
    /**
     * Without an earlier reference, this session's clean timed laps while the corners still come from
     * them (FBBD-409): until the learning laps are done, a faster lap sets them again. Empty otherwise.
     */
    private val learningFrom = mutableListOf<TracedLap>()

    /** The lap the corners were last set again from (FBBD-409); 0 when never. */
    var relearnedFrom = 0
        private set

    /** The car's gears from the sessions (FBBD-326), to read the gear of a pass. */
    private val gearbox = earlier?.gearbox
    private val learningLaps =
        if (sameDay && book != null) minOf(settings.learningLaps, WarmUpLaps) else settings.learningLaps

    private var cursor: PathCursor? = null
    private var meters: List<PassMeter> = emptyList()
    private val lapPasses = mutableListOf<CornerPass>()

    private var timedLaps = 0
    private var bestLapMicros: Long? = null
    private var bestTraced: TracedLap? = null
    private var bestPassesOn: Triple<CornerBook, Int, Map<Int, CornerPass>>? = null
    private var seq = 0

    /**
     * The plan for the straight being driven: the next corner, what to say there if anything, and
     * whether its corner cue was [said] already.
     */
    private class Plan(val corner: Int, val lap: Int, val cue: Cue?, val said: Boolean = false)

    private var plan: Plan? = null

    /**
     * A cue for the corner after the next one, said on this straight because the straight before its
     * own corner is too short for any form of it (FBBD-404); null when there is none on this lap.
     */
    private var ahead: Plan? = null
    private val openCues = mutableMapOf<Int, Cue>()

    /** A lap time to say; [alone]: nothing else was said on its lap, so it goes before a corner cue. */
    private class PendingLap(
        val text: String,
        val lap: Int,
        val expiresMicros: Long,
        val alone: Boolean = false,
        /** The gap alone, without the corner it lost most in, for a straight too short for [text] (FBBD-504). */
        val short: String? = null,
    )

    /** Cues said about the lap being driven. */
    private var saidOnLap = 0

    private var pendingLap: PendingLap? = null

    /** The lap time said last: put back when it was not heard ([unsaid]), so it is not lost (FBBD-504). */
    private var saidLap: PendingLap? = null

    private val praises = PraiseQueue()

    /** Corner cues held back since the last update (FBBD-414). */
    private val skips = mutableListOf<CueSkip>()

    /** The out-lap's plan cue (UI-174 A) is still to be said: until it is, or the first lap ends. */
    private var planPending = true

    /**
     * The time to find in the corners the plan cue named, by the line plan ([focusSeconds]), once
     * said; null before, or when the plan gives none for them.
     */
    var plannedSeconds: Double? = null
        private set

    /** The corners being coached, once known. */
    val corners: List<Corner> get() = book?.map?.corners.orEmpty()

    /** The fastest pass so far of each corner. */
    val targetPasses: List<CornerPass> get() = book?.targets?.filterNotNull().orEmpty()

    /** The corners the driver picked, by number, once the corners are known. */
    val pickedCorners: Set<Int> get() = book?.picked.orEmpty()

    /** The corners of the session focus (FBBD-20), by number, the primary's first, once the corners are known. */
    val focusCorners: List<Int> get() = book?.chosen?.let { (it.primary + it.secondary).distinct() }.orEmpty()

    /**
     * Why the coach says nothing about corners now (FBBD-202): [CoachEvents.PIT_LANE] after a lap that
     * ended in the pit lane, [CoachEvents.COOLING_DOWN] once the car lifted off to cool down,
     * [CoachEvents.OUT_LAP] leaving the pits before a corner at race pace (FBBD-520),
     * [CoachEvents.WET_TRACK] while the track is [wet] (FBBD-403); else null.
     */
    val quietReason: String?
        get() = when {
            inLap.inPitLane -> CoachEvents.PIT_LANE
            inLap.cruising -> CoachEvents.COOLING_DOWN
            inLap.leavingPits -> CoachEvents.OUT_LAP
            wet -> CoachEvents.WET_TRACK
            else -> null
        }

    /**
     * The weather says the track is damp or wet (FBBD-403): the reference's braking points and apex
     * speeds come from dry laps, so no corner cue asks for them; lap times are still said.
     */
    var wet = false

    /** The lap being driven, as live timing numbers it. */
    val lapNumber: Int get() = laps.timer.lapNumber

    val phase: CoachPhase
        get() = when {
            settings.verbosity < Verbosity.Focus -> CoachPhase.Quiet
            book == null || timedLaps < learningLaps -> {
                // With no earlier reference the corners come from this session's first timed lap: at least one.
                val needed = if (book == null) maxOf(learningLaps, 1) else learningLaps
                CoachPhase.Learning(minOf(timedLaps, needed), needed)
            }
            else -> CoachPhase.Coaching
        }

    /**
     * The coach at [fix]. [voiceFree] is false while the voice is still saying the last phrase: nothing
     * is said over it, and a cue waits on its straight while it still fits (FBBD-253).
     */
    @Suppress("CyclomaticComplexMethod") // The coach's steps on each fix, in order.
    fun update(fix: CoachFix, voiceFree: Boolean = true): CoachUpdate {
        val events = laps.update(fix)
        speech.onSpeed(fix.tMicros, laps.speedKmh)
        speech.fixAgeMicros = fix.ageMicros
        speech.voiceFree = voiceFree
        val results = mutableListOf<CueResult>()
        for (e in events) if (e is LapEvent.LapDone) onLapDone(e.lap, fix.tMicros, results)
        val position = laps.position
        val along = position?.let { p -> cursor?.along(p) }
        if (along == null) meters.forEach(PassMeter::lost)
        if (along != null) {
            val reading = PassReading(
                book?.map?.offset(position!!, along), laps.throttlePct, laps.steerDeg, position, laps.rpm,
            )
            for (m in meters) {
                val pass = m.add(along, fix.tMicros, laps.speedKmh, laps.speedMeasured, reading)
                pass?.let { onPass(it, fix.tMicros)?.let(results::add) }
            }
        }
        inLap.update(fix.tMicros, laps.speedKmh, along?.takeIf { book?.onStraight(it) == true }, book?.map?.path)
        val cue = when {
            settings.verbosity == Verbosity.Off || inLap.inPitLane -> null
            along == null -> speakPlan(fix.tMicros, null) ?: speakLapTime(fix.tMicros, null, anywhere = true)
            else -> speakPlan(fix.tMicros, along) ?: speakRefocus(fix.tMicros, along) ?: speak(fix.tMicros, along)
        }
        // A lap time said now is the last lap's.
        if (cue != null && cue.lap == laps.timer.lapNumber) saidOnLap++
        val skipped = skips.toList().also { skips.clear() }
        return if (cue == null && results.isEmpty() && skipped.isEmpty()) {
            CoachUpdate.None
        } else {
            CoachUpdate(listOfNotNull(cue), results, skipped)
        }
    }

    private fun onLapDone(lap: Lap, now: Long, results: MutableList<CueResult>) {
        // A corner whose window ends at the line is measured now, before its lap's passes are used.
        for (m in meters) {
            m.finish(lap.endMicros, laps.speedKmh)?.let { pass -> onPass(pass, now)?.let(results::add) }
        }
        val timed = lap.kind == LapKind.Timed
        // A lap with a GNSS gap (audit A11) is timed and said, but sets no corners and no targets.
        val clean = lap.countsForBest
        val traced = laps.finished.lastOrNull { it.lap.number == lap.number }
        // Measured before the lap's passes become targets.
        val lostIn = lostMostIn(lap)
        if (clean) {
            val was = book
            book = bookAfter(traced)?.also { if (it !== was) withRival(it) }
        }
        lapPasses.clear()
        // A praise still waiting when a cooling-down lap ends goes with the rest of that lap's speech.
        val cooled = inLap.cruising
        // A lap out of the pit lane (FBBD-520): its time went in the pit lane, so it is not said.
        val outLap = inLap.outLap
        val inPits = inLap.onLapDone(laps.speedKmh, book?.map?.path)
        if (inPits) pendingLap = null
        // The out-lap is the first lap that ends on track: a session started in the pits crosses the line there first.
        if (!inPits) planPending = false
        val flying = !inPits && !outLap
        praises.onLapDone(!flying, cooled)
        if (timed) onTimedLap(lap, now, say = flying, lostIn = lostIn, traced = traced)
        refocus = refocusAfter(lap.number, timed && flying && !cooled)
        cursor = book?.map?.cursor()
        meters = book?.map?.meters(laps.timer.lapNumber).orEmpty()
        meters.forEach { it.start(lap.endMicros, laps.speedKmh) }
        plan = null
        ahead = null
        openCues.clear()
        saidOnLap = 0
    }

    /**
     * At a track without an earlier reference (FBBD-409): while the learning laps are not done, a clean
     * lap faster than every one before sets the corners again, as the driver learns the track, and
     * this session's clean laps are measured on them. Null when the corners stay as they are; after
     * the learning laps they never change, so cues and their results stay comparable.
     */
    @Suppress("ReturnCount") // Each early return keeps the corners as they are.
    private fun relearned(traced: TracedLap?): CornerBook? {
        if (learningFrom.isEmpty() || traced == null) return null
        if (timedLaps >= learningLaps) {
            learningFrom.clear()
            return null
        }
        val faster = learningFrom.all { traced.lap.timeMicros < it.lap.timeMicros }
        learningFrom += traced
        if (!faster) return null
        val nb = cornersFrom(traced, picked) { identified(it, laps.frame, identity) } ?: return null
        val passes = learningFrom.flatMap { nb.map.passes(it.trace, it.lap.number) }
        // The new book already holds [traced]'s passes as targets: each pass counts once (FBBD-177).
        nb.onTimedLap(passes.filter { it.lap != traced.lap.number })
        passes.forEach { nb.onPass(it, cruising = false) }
        relearnedFrom = traced.lap.number
        return nb
    }

    /**
     * The corners after clean lap [traced]: set from it when there are none yet, else set again while
     * learning a new track ([relearned]), else the same, with the lap's passes as targets where faster.
     */
    private fun bookAfter(traced: TracedLap?): CornerBook? {
        val b = book
        if (b == null) {
            val first = traced?.let { t -> cornersFrom(t, picked) { identified(it, laps.frame, identity) } }
            if (first != null && traced != null) learningFrom += traced
            return first
        }
        return relearned(traced) ?: b.also { it.onTimedLap(lapPasses) }
    }

    /**
     * The corner the lap just driven, [lap], lost most time in (FBBD-504): its pass slowest against
     * the same corner on the best lap, the lap its gap is said to (FBBD-527), by at least [LostInMicros]
     * and by at least [LostInShare] of the lap's whole gap, so the corner named is where the lap's time
     * went. Null while learning, on a [wet] track, with corner cues off, on a new best, or when no
     * corner explains the gap: a loss spread over the lap, or one in a pass too weak to coach from
     * (a spin, a gap in positions) or driven cooling down, names no other corner instead.
     */
    @Suppress("ReturnCount") // Each early return names no corner.
    private fun lostMostIn(lap: Lap): Corner? {
        val b = book
        // A wet track (FBBD-403): the dry targets say nothing about where this lap lost time.
        val coaching = settings.verbosity >= Verbosity.Focus && timedLaps >= learningLaps
        if (b == null || wet || !coaching) return null
        val gap = bestLapMicros?.let { lap.timeMicros - it }?.takeIf { it > 0 } ?: return null
        val onBest = bestLapPasses(b) ?: return null
        val worst = lapPasses.filterNot { it.unusable() }.mapNotNull { pass ->
            onBest[pass.corner]?.takeIf { !it.unusable() }?.let { pass to pass.timeMicros - it.timeMicros }
        }.maxByOrNull { it.second } ?: return null
        val enough = worst.second >= LostInMicros && worst.second >= (gap * LostInShare).toLong()
        return if (enough) b.map.corners.getOrNull(worst.first.corner - 1) else null
    }

    /** The best lap's passes on [b]'s corners, by corner number; null before a best lap with a trace. */
    private fun bestLapPasses(b: CornerBook): Map<Int, CornerPass>? = bestTraced?.let { traced ->
        bestPassesOn?.takeIf { it.first === b && it.second == traced.lap.number }?.third
            ?: b.map.passes(traced.trace, traced.lap.number).associateBy { it.corner }
                .also { bestPassesOn = Triple(b, traced.lap.number, it) }
    }

    /**
     * A timed lap is done; its time is said if [say] (not after an in-lap). A new best is said as its
     * time; any other lap as its gap to the best and the corner it lost most in, [lostIn] (FBBD-504).
     */
    private fun onTimedLap(lap: Lap, now: Long, say: Boolean, lostIn: Corner?, traced: TracedLap?) {
        timedLaps++
        val best = bestLapMicros
        val isBest = !lap.gnssGap && (best == null || lap.timeMicros < best)
        if (isBest) {
            bestLapMicros = lap.timeMicros
            // The best lap's trace, to measure the next laps' corners against (FBBD-527).
            bestTraced = traced
        }
        val behind = best?.let { lap.timeMicros - it }?.takeIf { !isBest && it >= 0 }
        if (say && settings.verbosity >= Verbosity.LapTimes) {
            pendingLap =
                PendingLap(
                    if (behind == null) {
                        phrases.lapTime(lap.timeMillis, isBest)
                    } else {
                        phrases.lapDelta(lap.timeMillis, behind / MicrosPerMilli, lostIn)
                    },
                    lap.number,
                    now + LapCueExpiryMicros,
                    alone = saidOnLap == 0,
                    short = if (behind == null || lostIn == null) {
                        null
                    } else {
                        phrases.lapDelta(lap.timeMillis, behind / MicrosPerMilli, null)
                    },
                )
        }
    }

    private fun onPass(pass: CornerPass, now: Long): CueResult? {
        // Leaving the pits (FBBD-520) is not race pace either: nothing is coached from or measured on it.
        val cruising = inLap.cruising || inLap.leavingPits
        book?.onPass(pass, cruising)
        // Back at race pace after a lift for traffic: coached again from the next corner (FBBD-252).
        inLap.onCornerPass(pass.timeMicros, book?.targets?.getOrNull(pass.corner - 1)?.timeMicros)
        if (!cruising) lapPasses += pass
        val cue = openCues.remove(pass.corner)
        val before = cue?.before
        // A pass too weak to coach from (FBBD-177), or driven cooling down, says nothing about whether
        // the cue worked: no result, so the review shows no gain and no Better or Not yet for it.
        val weak = pass.unusable() || cruising
        val result = if (cue == null || before == null || weak) {
            null
        } else {
            val gain = before.timeMicros - pass.timeMicros
            val confidence = confidenceOf(passDoubts(pass))
            val outcome = book?.map?.corners?.getOrNull(pass.corner - 1)
                ?.let { outcomeOf(cue, before, pass, it, confidence, gearbox) }
            outcome?.let { book?.judge(pass.corner - 1, it, pass) }
            CueResult(now, cue, pass, improved(cue, before, pass, gearbox), gain, confidence, outcome)
        }
        val mayPraise = !cruising && settings.verbosity >= Verbosity.Focus && timedLaps >= learningLaps
        val b = book
        if (mayPraise && b != null && !praises.praised(pass.lap)) {
            praiseFor(b, pass, result, now, phrases, praises::bestYetSaid)?.let(praises::offer)
        }
        return result
    }

    /**
     * [cue] was not heard (it came too late to say, or the voice refused it): nothing is measured
     * against it, and its corner may be cued again on the next lap.
     */
    fun unsaid(cue: Cue) {
        speech.unsaid(cue)
        when (cue.kind) {
            CueKind.Praise -> praises.unsaid(cue)
            // A lap time asked for too late (a stalled phone) waits for the next chance, until it expires.
            CueKind.LapTime -> saidLap?.takeIf { it.lap == cue.lap && pendingLap == null }?.let { pendingLap = it }
            else -> unsaidCorner(cue)
        }
    }

    /** Corner cue [cue] was not heard: nothing is measured against it, and its corner may be cued again. */
    private fun unsaidCorner(cue: Cue) {
        val corner = cue.corner ?: return
        if (openCues[corner]?.seq == cue.seq) openCues.remove(corner)
        plan?.takeIf { it.corner == corner && it.lap == cue.lap }?.let { plan = Plan(corner, it.lap, null) }
        ahead?.takeIf { it.corner == corner && it.lap == cue.lap }?.let { ahead = Plan(corner, it.lap, null) }
        book?.cuedOnLap?.let { if (it[corner - 1] == cue.lap) it[corner - 1] = NeverCued }
    }

    /**
     * The sound of cue [seq] did not play to its end (cut off, an error; FBBD-416): like a cue not said,
     * nothing is measured against it, so no result, praise or coaching credit comes from it.
     */
    fun unheard(seq: Int) {
        openCues.values.firstOrNull { it.seq == seq }?.let(::unsaid)
    }

    /** At most one cue for this fix, with the car [along] the reference path. */
    @Suppress("ReturnCount", "CyclomaticComplexMethod") // Each early return is a reason to stay quiet on this fix.
    private fun speak(now: Long, along: Double): Cue? {
        // Cooling down: no advice, but the time of the lap just driven is still said.
        if (inLap.cruising) return speakLapTime(now, null, anywhere = true)
        // A wet track: the dry reference's targets are not for now (FBBD-403); only the lap time.
        if (wet) return speakLapTime(now, null, anywhere = true)
        val b = book ?: return null
        val next = b.next(along) ?: return null
        val lap = laps.timer.lapNumber
        // Still in the previous corner: not on the straight yet.
        val previous = b.map.corners.getOrNull(next.number - 2)
        if (previous != null && along < b.zoneEnd(previous) + ClearOfCornerMeters) return null
        val p = plan?.takeIf { it.corner == next.number && it.lap == lap }
            ?: ahead?.takeIf { it.corner == next.number && it.lap == lap && it.said }?.also { plan = it }
            ?: Plan(next.number, lap, cornerCue(b, next, now)).also { plan = it }
        val zoneStart = b.zoneStart(next)
        val time = speech.timeTo(b.map.path, along, zoneStart)
        // Nothing to say about the next corner: the one after it, when its own straight is too short (FBBD-404).
        // Only on a straight nothing was said on yet: one cue per straight (FBBD-27).
        val early = if (p.cue == null && !p.said && speech.leftStraight) aheadOf(b, next, lap, now) else null
        val cue = p.cue ?: early?.cue
        // Praise first, when it and this straight's corner cue both fit (UI-94 A: else the cue wins).
        // A praise found only after the straight's cue or lap time was said (the cue starts early, FBBD-47)
        // waits for no other straight: one cue per straight (FBBD-27), and the cue won.
        if (!speech.leftStraight) praises.clear()
        // The time of a lap the coach said nothing else on goes first (FBBD-244: no silent laps); the
        // corner cue follows when it still fits, else waits for the next lap.
        // With an exercise (FBBD-418) its cue is the only one: a lap time never keeps it off the
        // straight after the line, which every lap would otherwise give to the time.
        val exerciseFirst = exercise != null && cue != null
        if (pendingLap?.alone == true && !exerciseFirst) speakLapTime(now, time)?.let { return it }
        val cueNeed = cue?.let { speech.needMicros(it.text) + MarginMicros } ?: 0L
        val praise = praises.next(now, time, speech.free(now)) { speech.needMicros(it.text) + MarginMicros + cueNeed }
        if (praise != null) return speech.said(praise.copy(seq = ++seq, tMicros = now, zoneMeters = zoneStart - along))
        return when {
            p.cue != null -> speakCorner(p.cue, now, time, zoneStart - along)
            cue != null -> speakCorner(cue, now, time, zoneStart - along) { ahead = it }
            else -> speakLapTime(now, time)
        }
    }

    /**
     * The cue for the corner after [next], to say on [next]'s straight (FBBD-404), or null: when the
     * straight from [next] to it is too short for even its shortest form, nothing would be said there.
     * Worked out once per lap, in its shortest form; a corner with nothing to say, or whose cue fits its own
     * straight, is left to that straight.
     */
    @Suppress("ReturnCount") // Each early return is a reason for no cue ahead.
    private fun aheadOf(b: CornerBook, next: Corner, lap: Int, now: Long): Plan? {
        val after = b.map.corners.getOrNull(next.number) ?: return null
        ahead?.takeIf { it.corner == after.number && it.lap == lap }?.let { return it.takeIf { p -> p.cue != null } }
        // Probed quietly: a corner held back here is logged once, on its own straight.
        val cue = cornerCue(b, after, now, log = false)
        val from = b.zoneEnd(next) + ClearOfCornerMeters
        val own = (b.map.path.timeAt(b.zoneStart(after)) - b.map.path.timeAt(from)).toLong()
        // Its shortest form: heard a corner early, it should be over soon and say little more than the target.
        val shortest = cue?.let { c -> (listOf(c) + shorter(c)).minBy { speech.needMicros(it.text) } }
        val tooShort = shortest != null && own < speech.needMicros(shortest.text) + MarginMicros
        ahead = Plan(after.number, lap, shortest.takeIf { tooShort })
        return ahead?.takeIf { it.cue != null }
    }


    /**
     * Says [full] when it fits on this straight; drops it once it no longer can. When the whole cue no
     * longer fits but its target alone does ([PhraseBook.shortCorner]), that is said instead. [zoneMeters]
     * is the distance to the braking zone, logged with the cue.
     */
    private fun speakCorner(
        full: Cue,
        now: Long,
        timeToZone: Long?,
        zoneMeters: Double,
        keep: (Plan) -> Unit = { plan = it },
    ): Cue? {
        var planned = full
        var need = speech.needMicros(planned.text) + MarginMicros
        // Too long for what is left of the straight: the target alone, if that fits (FBBD-242); a cue
        // of two then says one of its two, first the first (UI-170 B), and only that is asked for.
        if (timeToZone != null && timeToZone < need) {
            shorter(planned).firstOrNull { timeToZone >= speech.needMicros(it.text) + MarginMicros }?.let {
                planned = it
                need = speech.needMicros(it.text) + MarginMicros
                keep(Plan(it.corner!!, it.lap, it))
            }
        }
        val late = timeToZone != null && timeToZone < need
        if (late) keep(Plan(planned.corner!!, planned.lap, null))
        val ready = timeToZone != null && !late && timeToZone <= need + LeadMicros
        if (!ready || !speech.free(now)) return null
        keep(Plan(planned.corner!!, planned.lap, null, said = true))
        pendingLap = null // One cue per straight.
        val cue = speech.said(planned.copy(seq = ++seq, tMicros = now, zoneMeters = zoneMeters))
        openCues[planned.corner] = cue
        book?.cuedOnLap?.set(planned.corner - 1, planned.lap)
        return cue
    }

    /**
     * Shorter forms of [cue], the first that fits is said: for an apex speed cue, what to change for
     * it ([speedCause], FBBD-502) with its number, then without; its target alone; then each of a cue
     * of two alone.
     */
    private fun shorter(cue: Cue): List<Cue> {
        val corner = cue.corner?.let { book?.map?.corners?.getOrNull(it - 1) }
        val second = cue.also
        val cause = corner?.let { c ->
            causeOfSpeed(cue, c)?.let { listOf(it, it.withPrecision(false)) }.orEmpty()
                .map { cue.copy(text = phrases.corner(c, it), advice = it, also = null) }.distinctBy { it.text }
        }.orEmpty()
        return cause + listOfNotNull(
            phrases.shortCorner(cue)?.let { cue.copy(text = it, also = null) },
            if (second != null && corner != null) {
                cue.copy(text = phrases.corner(corner, second), advice = second, also = null)
            } else {
                null
            },
        )
    }

    /** The last lap's pass of corner [i], or when the last lap was cooled down there, the lap before's at race pace. */
    private fun lastAtPace(b: CornerBook, i: Int, lap: Int): CornerPass? {
        val recent = b.lastPass[i]?.takeIf { it.lap == lap - 1 }
        return b.lastAtPace[i]?.takeIf { recent != null && (it === recent || it.lap == lap - 2) }
    }

    /**
     * What [cue]'s usual pass did to lose its apex speed ([speedCause]), for a precise [Advice.CarrySpeed]
     * cue only, and only what the last pass still needs ([stillNeedsCause], FBBD-410).
     */
    @Suppress("ReturnCount") // No book, no apex speed cue, or no passes: no cause.
    private fun causeOfSpeed(cue: Cue, corner: Corner): Advice? {
        val b = book ?: return null
        val pass = cue.before
        val target = cue.target
        val last = lastAtPace(b, corner.number - 1, cue.lap)
        val speed = (cue.advice as? Advice.CarrySpeed)?.takeIf { it.precise }
        if (speed == null || pass == null || target == null) return null
        if (last == null) return null
        val planned = b.plannedGear(corner.number - 1)
        return speedCause(pass, target, corner, planned, gearbox) {
            stillNeedsCause(it, last, target, corner, planned, gearbox) &&
                !b.isSettled(it, last, target, corner, gearbox)
        }
    }

    /**
     * Says on the out-lap, once, which corners the session works on (UI-174 A): the focus corners
     * ([CornerBook.focus]), when the session started from an analysis ([focus]) and the corners are
     * known. On a straight it is said only when heard in full before the next braking zone; off the
     * corner map ([along] null) as soon as the car is moving and not braking. Dropped when the first
     * lap that ends on track does: the out-lap.
     */
    @Suppress("ReturnCount") // Each early return is a reason to say nothing on this fix.
    private fun speakPlan(now: Long, along: Double?): Cue? {
        // A wet track (FBBD-403): no corner plan either; it is said once the track is dry.
        if (!planPending || wet) return null
        val b = book
        if (settings.verbosity < Verbosity.Focus || focus.isEmpty() || b == null) {
            planPending = false
            return null
        }
        if (along != null && !b.onStraight(along)) return null
        val corners = b.focus().mapNotNull { b.map.corners.getOrNull(it - 1) }
        if (corners.isEmpty()) {
            planPending = false
            return null
        }
        val turns = corners.map { it.label }
        val text = phrases.plan(turns, corners.map { it.name })
        val next = along?.let(b::next)
        val time = next?.let { speech.timeTo(b.map.path, along, b.zoneStart(it)) }
        val fits = if (next != null) {
            time != null && time >= speech.needMicros(text) + MarginMicros
        } else {
            speech.kmh >= MinCueSpeedKmh
        }
        if (!fits || !speech.free(now)) return null
        planPending = false
        plannedSeconds = corners.mapNotNull { c -> c.cornerId?.let(focusSeconds::get) }
            .takeIf { it.isNotEmpty() }?.sum()
        return speech.said(Cue(++seq, now, laps.timer.lapNumber, CueKind.Plan, text, turns = turns))
    }

    /**
     * After [lap] (FBBD-505): focus corners with nothing to say for [StaleLaps] laps rest, and the
     * corners that took their places, to say on the next lap at [Verbosity.Focus] ([say]) when not said
     * before; null when none. Not while learning, nor with an exercise (FBBD-418).
     */
    private fun refocusAfter(lap: Int, say: Boolean): List<Int>? {
        val b = book?.takeIf { timedLaps >= learningLaps } ?: return null
        val (moved, rested) = b.rotate(lap)
        fun label(c: Int) = b.map.corners.getOrNull(c - 1)?.label ?: c
        if (rested.isNotEmpty()) focusMove = FocusMove(lap, rested.map(::label), moved.map(::label))
        // Each corner is said once a session: coming back in later, its cue says it.
        val came = moved.filter { it !in refocused }
        return came.takeIf { it.isNotEmpty() && say && settings.verbosity == Verbosity.Focus }
    }

    /**
     * Says once, on the lap after the focus moved (FBBD-505), which corners came into it: "Now, Turn 8".
     * On a straight, only when heard in full before the next braking zone, and after a lap time that
     * goes first; dropped when the lap ends.
     */
    @Suppress("ReturnCount") // Each early return is a reason to say nothing on this fix.
    private fun speakRefocus(now: Long, along: Double): Cue? {
        val came = refocus ?: return null
        // Not cooling down nor on a wet track, and a lap time the coach said nothing else with goes first.
        if (wet || inLap.cruising || pendingLap?.alone == true) return null
        val b = book?.takeIf { it.onStraight(along) } ?: return null
        val corners = came.mapNotNull { b.map.corners.getOrNull(it - 1) }
        val turns = corners.map { it.label }
        val text = phrases.refocus(turns, corners.map { it.name })
        val next = b.next(along)
        val time = next?.let { speech.timeTo(b.map.path, along, b.zoneStart(it)) }
        val fits = if (next != null) {
            time != null && time >= speech.needMicros(text) + MarginMicros
        } else {
            speech.kmh >= MinCueSpeedKmh
        }
        if (!fits || !speech.free(now)) return null
        refocus = null
        refocused += came
        return speech.said(Cue(++seq, now, laps.timer.lapNumber, CueKind.Refocus, text, turns = turns))
    }

    /**
     * Says the pending lap time if it is heard in full before the next braking zone, [timeToZone] away.
     * Off the corner map ([anywhere]) nothing is known about braking zones, so it goes as soon as the
     * car is not braking.
     */
    private fun speakLapTime(now: Long, timeToZone: Long?, anywhere: Boolean = false): Cue? {
        val pending = pendingLap?.takeIf { now <= it.expiresMicros }
        if (pending == null) pendingLap = null
        // The whole of it, else the gap alone when only that is heard before the braking zone (FBBD-504).
        val text = pending?.let { p ->
            listOfNotNull(p.text, p.short).firstOrNull { t ->
                anywhere || (timeToZone != null && timeToZone >= speech.needMicros(t) + MarginMicros)
            }
        }
        if (pending == null || text == null || !speech.free(now)) return null
        pendingLap = null
        saidLap = pending
        return speech.said(Cue(++seq, now, pending.lap, CueKind.LapTime, text))
    }

    /**
     * The corner cue for [corner] on this straight, or null if there is nothing to say. Towards the
     * corner's own target first; once that gave no cue on [PlateauLaps] laps in a row, towards its
     * theoretical best and then the rival's lap (FBBD-505). [log]: held-back cues are reported and the
     * lap counts towards a plateau; a quiet probe ([aheadOf]) does neither.
     */
    @Suppress("ReturnCount") // The exercise's cue, or a reason for none, or the cue.
    private fun cornerCue(b: CornerBook, corner: Corner, now: Long, log: Boolean = true): Cue? {
        val i = corner.number - 1
        val lap = laps.timer.lapNumber
        // The last lap's pass, or when the last lap was cooled down there, the lap before's at race pace.
        val last = lastAtPace(b, i, lap)
        val target = b.confirmed(i)?.takeIf { it !== last }
        exercise?.advice?.let { return exerciseCue(b, corner, now, lap, last, it) }
        if (last == null || target == null || !mayCue(b, corner, lap)) return null
        val held = mutableListOf<CueSkip>()
        val own = targetCue(b, corner, now, last, target, TargetSource.Own, held)
        // The driver stopped improving here (FBBD-505): a further target, faster than his own.
        val cue = own ?: b.takeIf { it.plateaued(i) }?.let { furtherCue(it, corner, now, last, target, held) }
        if (log) {
            b.judged(i, lap, own = own != null, cued = cue != null)
            // One report per corner and lap: why its own target's cue was held back.
            if (cue == null) held.firstOrNull()?.let(skips::add)
        }
        return cue
    }

    /**
     * The cue at [corner] towards a target beyond the own [target] (FBBD-505): the corner's theoretical
     * best when faster than it, else the rival's pass when faster than it; null when neither asks for anything.
     */
    @Suppress("LongParameterList") // The corner, the passes and where held-back cues go.
    private fun furtherCue(
        b: CornerBook,
        corner: Corner,
        now: Long,
        last: CornerPass,
        target: CornerPass,
        held: MutableList<CueSkip>,
    ): Cue? {
        val i = corner.number - 1
        return b.ideal(i)?.takeIf { it.timeMicros < target.timeMicros }
            ?.let { targetCue(b, corner, now, last, it, TargetSource.Ideal, held) }
            ?: b.rival(i)?.takeIf { it.timeMicros < target.timeMicros }
                ?.let { targetCue(b, corner, now, last, it, TargetSource.Rival, held) }
    }

    /**
     * The cue at [corner] from [last] towards [target], from [source] (FBBD-505), or null. A cue held
     * back for weak evidence (FBBD-414) goes to [held].
     */
    @Suppress("LongParameterList") // The corner, the passes and where the target came from.
    private fun targetCue(
        b: CornerBook,
        corner: Corner,
        now: Long,
        last: CornerPass,
        target: CornerPass,
        source: TargetSource,
        held: MutableList<CueSkip>,
    ): Cue? {
        val i = corner.number - 1
        val lap = laps.timer.lapNumber
        // What he usually does here lately, not the last pass alone (FBBD-410).
        val usual = b.usual(i, last, target)
        val unidentified = identity != null && corner.cornerId == null
        // How far to trust it stays the last pass's: its loss against the corner's recent spread (FBBD-414).
        val doubts = cueDoubts(last, target, b.losses[i].toList(), unidentified)
        val confidence = confidenceOf(doubts)
        // Low: weak evidence gives no advice at all; Medium: advice without its number.
        val advice = b.advice(corner, usual, last, target, gearbox)
        if (!confidence.advises && advice.isNotEmpty()) {
            held += CueSkip(now, lap, corner.number, corner.label, corner.cornerId, doubts)
        }
        val asked = advice.takeIf { confidence.advises }.orEmpty()
            .map { it.withPrecision(confidence.precise) }
        val also = asked.getOrNull(1)
        return asked.firstOrNull()?.let { advice ->
            Cue(
                0, now, lap, CueKind.Corner, phrases.corner(corner, advice, also), corner.number, advice, usual, target,
                turn = corner.label, turnName = corner.name, cornerId = corner.cornerId, confidence = confidence,
                doubts = doubts, also = also, source = source.takeIf { it != TargetSource.Own },
                identityRevision = identity?.number.takeIf { corner.cornerId != null },
            )
        }
    }

    /**
     * The exercise's cue (FBBD-418) at its corner, the only one coached: said with no number and no
     * target pass, once the corner was driven at pace last lap on a usable pass ([unusable]). The
     * brake-to-throttle interval is measured after the session, outside the live pass.
     */
    @Suppress("LongParameterList")
    private fun exerciseCue(
        b: CornerBook,
        corner: Corner,
        now: Long,
        lap: Int,
        last: CornerPass?,
        advice: Advice,
    ): Cue? {
        // A pass with a GNSS gap or a near-stop (passDoubts) is no baseline for the next one.
        if (last == null || last.unusable() || !mayCue(b, corner, lap)) return null
        return Cue(
            0, now, lap, CueKind.Corner, phrases.corner(corner, advice), corner.number, advice, last,
            turn = corner.label, turnName = corner.name, cornerId = corner.cornerId,
            identityRevision = identity?.number.takeIf { corner.cornerId != null },
        )
    }

    private fun mayCue(b: CornerBook, corner: Corner, lap: Int): Boolean {
        val learned = settings.verbosity >= Verbosity.Focus && timedLaps >= learningLaps
        // The driver gets a lap to try the last cue.
        val rested = b.cuedOnLap[corner.number - 1] != lap - 1
        // With an exercise picked (FBBD-418) only its corner is coached, at any verbosity.
        val full = settings.verbosity == Verbosity.Full && !b.chosen.only
        return learned && rested && (full || corner.number in b.focus())
    }
}

/**
 * What to ask for at a corner, given the last pass and the fastest one (FBBD-97); null if nothing.
 * With the [corner], the advice also says the target (FBBD-242): where the asked-for brake point is,
 * in metres before the corner's start ([brakeAnchor]; none without a start), or the apex speed to reach.
 */
fun advise(pass: CornerPass, target: CornerPass, corner: Corner? = null): Advice? {
    if (pass.timeMicros - target.timeMicros < MinLossMicros) return null
    // A corner taken on a lift (FBBD-307) has no braking to move.
    val brake = if (corner?.braked == false) 0.0 else pass.brakeAt - target.brakeAt // Negative: braked earlier.
    val speed = pass.minKmh - target.minKmh
    val slower = speedTolerance(pass, target)
    // A planned step beyond his best (FBBD-312) is asked for until half of it is driven, even when
    // shorter than the tolerance.
    val later = brakeLaterTolerance(target)
    return when {
        brake <= -later -> {
            val metres = maxOf(MetresStep, (min(-brake, MaxBrakeLaterMeters) / MetresStep).roundToInt() * MetresStep)
            Advice.BrakeLater(metres, at = corner?.let { metresBefore(it, pass.brakeAt + metres) })
        }
        speed <= -slower && brake >= BrakeToleranceMeters -> {
            val metres = maxOf(MetresStep, (brake / MetresStep).roundToInt() * MetresStep)
            Advice.BrakeEarlier(metres, at = corner?.let { metresBefore(it, pass.brakeAt - metres) })
        }
        speed <= -slower -> {
            val kmh = min(-speed, MaxCarryKmh).roundToInt()
            Advice.CarrySpeed(kmh, goalKmh = corner?.let { (pass.minKmh + kmh).roundToInt() })
        }
        else -> null
    }
}

/**
 * How much slower at the apex than [target] [pass] may be before it is asked to carry more speed
 * (FBBD-540): the shared threshold of the lap analysis ([scaledThreshold]), the difference that
 * explains half of what the pass lost over the corner window, never below [LiveSpeedFloorKmh] (one
 * pass repeats to that) nor above [SpeedToleranceKmh]. A pass that lost 0.1 s over a 7 s corner at
 * 126 km/h is asked from 2 km/h, one that lost 0.4 s from 3 km/h.
 */
fun speedTolerance(pass: CornerPass, target: CornerPass): Double = scaledThreshold(
    LiveSpeedFloorKmh,
    SpeedToleranceKmh,
    speedToExplain(
        (pass.timeMicros - target.timeMicros) / MicrosPerSecond,
        target.timeMicros / MicrosPerSecond,
        target.minKmh,
    ),
)

/**
 * How much earlier than [target] a pass may brake before it is asked to brake later: [BrakeToleranceMeters],
 * or half a planned step beyond his best (FBBD-312) when that is shorter.
 */
internal fun brakeLaterTolerance(target: CornerPass): Double =
    target.plannedBrakeLaterMeters.takeIf { it > 0 }?.let { min(BrakeToleranceMeters, it / 2.0) }
        ?: BrakeToleranceMeters

/**
 * Where a brake point [brakeAt] along the reference path is counted to (FBBD-242, UI-89 A): the
 * start of the corner ([Corner.entryAt]), the point the lap analysis measures braking to and the
 * driver can see. Null when the corner has no start (no track identity), or the brake point is not
 * before it: then the cue says the change alone (FBBD-502), never a distance to the apex, which the
 * driver cannot see from the brake point.
 */
fun brakeAnchor(corner: Corner, brakeAt: Double): Double? =
    corner.entryAt?.takeIf { it - brakeAt >= MetresStep }

/** [brakeAt] in metres before [corner]'s start ([brakeAnchor]), to [MetresStep]; null when not before it. */
private fun metresBefore(corner: Corner, brakeAt: Double): Int? = brakeAnchor(corner, brakeAt)?.let { anchor ->
    ((anchor - brakeAt) / MetresStep).roundToInt().times(MetresStep).takeIf { it >= MetresStep }
}

/**
 * Whether [after] moved the way [advice] asked, from [before]: at least half of what was asked. A line
 * cue at a corner without a turn never counts as moved.
 */
fun improved(advice: Advice?, before: CornerPass, after: CornerPass, gearbox: Gearbox? = null): Boolean =
    when (advice) {
        is Advice.BrakeLater -> after.brakeAt - before.brakeAt >= advice.meters / 2.0
        is Advice.BrakeEarlier ->
            before.brakeAt - after.brakeAt >= maxOf(advice.meters ?: 0, BrakeToleranceMeters.toInt()) / 2.0
        is Advice.CarrySpeed -> after.minKmh - before.minKmh >= advice.kmh / 2.0
        is Advice.Line -> improvedLine(advice.tighterMeters, before, after, advice.turn)
        is Advice.Throttle -> improvedPickup(advice.earlierMeters, before, after)
        is Advice.Steer -> before.steering?.let { b ->
            after.steering?.let { improvedSteering(advice.what, b, it) }
        } ?: false
        is Advice.Gear -> improvedGear(advice.gear, after, gearbox)
        // Back on the throttle sooner after the brake (FBBD-418): the pickup moved earlier.
        is Advice.BrakeToThrottle -> improvedPickup(ExercisePickupMeters, before, after)
        null -> after.timeMicros < before.timeMicros
    }

/** Whether [after] moved the way every part of [cue] asked (UI-170 B). */
fun improved(cue: Cue, before: CornerPass, after: CornerPass, gearbox: Gearbox? = null): Boolean =
    cue.asked.ifEmpty { listOf(null) }.all { improved(it, before, after, gearbox) }
