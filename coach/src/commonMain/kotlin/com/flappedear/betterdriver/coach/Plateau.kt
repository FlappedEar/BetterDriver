package com.flappedear.betterdriver.coach

// When the driver stops improving (FBBD-505). A corner's own target is the second fastest pass
// (FBBD-177): once the passes are as fast as that one, every cue is below MinLossMicros or within
// the corner's usual spread (FBBD-414), and the coach goes quiet for the rest of the session. Two
// more targets come in then, in order: the corner's theoretical best of this driver's own passes
// ([idealPass]), and a faster driver's lap ([CueEngine]'s rival). At Verbosity.Focus a focus corner
// that stays quiet even so rests for a few laps and the next corner takes its place, said once
// ("Now, Turn 8").

/**
 * A corner's own target gave no cue on this many of its laps in a row (FBBD-505): the cue looks to
 * the corner's theoretical best and then the rival's lap instead.
 */
const val PlateauLaps = 2

/** A focus corner with no cue at all on this many of its laps in a row rests (FBBD-505). */
const val StaleLaps = 3

/** A resting focus corner is out of the focus for this many laps, then comes back (FBBD-505). */
const val RestLaps = 4

/**
 * The focus moved after [lap] (FBBD-505): [rested] focus corners had no cue for [StaleLaps] laps,
 * [came] took their places (empty when no corner had time to find). Corner numbers as said.
 */
data class FocusMove(val lap: Int, val rested: List<Int>, val came: List<Int>)

/** Passes of each corner kept for its theoretical best. */
internal const val IdealHistory = 50

/** Where a corner cue's target came from (FBBD-505), logged with the cue as `src=`. */
enum class TargetSource(val code: String) {
    /** The corner's second fastest pass, or the line plan's aim: the cue as before FBBD-505. */
    Own("own"),

    /** The theoretical best of the driver's own passes: the entry of one, the exit of another ([idealPass]). */
    Ideal("ideal"),

    /** A faster driver's lap: an iRacing lap in Virtual BetterDriver, an imported lap in BetterDriver. */
    Rival("rival"),
    ;

    companion object {
        fun parse(code: String?): TargetSource? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The theoretical best of one corner from [passes] (FBBD-505): the time to the apex of one pass and
 * the time from the apex of another, each the second best of its half ([ConfirmingPasses]) so either
 * half has been driven on two passes at least, like the own target (FBBD-177). The braking, the apex
 * and its speed are the entry pass's; the throttle point is the exit pass's. Null with fewer than two
 * usable passes that have the time to the apex, or when one pass gives both halves: then
 * it is no further target than the own one.
 */
fun idealPass(passes: List<CornerPass>): CornerPass? {
    val timed = passes.filter { !it.unusable() && it.apexMicros != null }
    fun exit(p: CornerPass) = p.timeMicros - p.apexMicros!!
    val entry = timed.sortedBy { it.apexMicros }.getOrNull(ConfirmingPasses - 1)
    val out = timed.sortedBy(::exit).getOrNull(ConfirmingPasses - 1)
    return if (entry == null || out == null || entry === out) null else entry.copy(
        timeMicros = entry.apexMicros!! + exit(out),
        pickupAt = out.pickupAt,
        gapMicros = maxOf(entry.gapMicros, out.gapMicros),
        intervalMicros = maxOf(entry.intervalMicros, out.intervalMicros),
        speedMeasured = entry.speedMeasured && out.speedMeasured,
        // The hands of two passes are not one pass's: no steering advice from a made-up pass.
        steering = null,
    )
}

/**
 * A rival's pass as a target (FBBD-505): another driver's hands and the planned steps of an aim are
 * not this driver's, so they are left out; how much later to brake or faster to go stays capped by
 * [MaxBrakeLaterMeters] and [MaxCarryKmh] as for any cue.
 */
internal fun asRival(pass: CornerPass): CornerPass =
    pass.copy(steering = null, plannedBrakeLaterMeters = 0, plannedGear = null)
