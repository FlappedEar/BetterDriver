package com.flappedear.betterdriver.coach

/** A lap that ends slower than this share of the reference lap's speed at the line ends in the pit lane. */
private const val PitLaneShare = 0.5

/** Slowing at least this hard, but less than braking ([CornerBrakingMps2]), is lifting off. */
private const val LiftMps2 = 1.0

/** Lifting off for this long on a straight is cooling down; easing off before braking is shorter. */
private const val LiftMicros = 3_000_000L

/** While lifting off the speed never rises by more than this from one fix to the next (receiver noise). */
private const val NoiseKmh = 0.5

/**
 * A lift counts as cooling down only from at least this share of the reference lap's speed there: below
 * it the car is still getting up to speed, out of the pit lane for example, not lifting from race pace.
 */
private const val AtPaceShare = 0.8

/**
 * While cooling down, a corner driven within this share of its fastest time is driven at race pace;
 * [BackAtPacePasses] of them in a row end the cool-down: the lift was for traffic (FBBD-252).
 */
private const val BackAtPaceShare = 1.05
private const val BackAtPacePasses = 2

/** The reference lap slowed over a stretch when it lost more than this. */
private const val ReferenceSlowerKmh = 2.0

private const val KmhPerMps = 3.6
private const val MicrosPerSecond = 1_000_000.0

/**
 * Whether the driver is on the in-lap (FBBD-202), where the coach says nothing:
 *
 * - **Cooling down.** On a straight the car slowed all the time for 3 s, gently: lifting off, not
 *   braking or easing off before braking, from near race pace ([AtPaceShare] of the reference lap's
 *   speed), where the reference lap did not slow (at Silesia Ring on 27 Sep 2026: about 1.5 m/s² from
 *   130 km/h, just past the line on the last lap). It lasts to the end of the lap. Getting up to speed
 *   out of the pit lane, at 70 km/h where the reference lap did 138, is not cooling down.
 * - **Pit lane.** A lap ended at less than half the reference lap's speed at the line: that lap was
 *   the in-lap. Its time is not said, and nothing is said until the car is back up to that speed.
 * - **Out-lap** (FBBD-520). The lap after one that ended in the pit lane, or a lap driven at less than
 *   half the reference lap's speed on the straight before its first corner (out of the pit lane past
 *   the line). Its time and the corner it lost in are not said: the time went in the pit lane. Its
 *   passes are not driven at race pace until one is within 5 % of that corner's fastest.
 *
 * A lift of 3 s for traffic quiets the coach too, until two corners in a row are driven within 5 % of
 * their fastest times ([onCornerPass]): at Silesia Ring on 27 Sep 2026 a lift just past the line went
 * on to a 137.4 s lap, silent to its end before FBBD-252. Real cool-down laps there were 8 to 150 %
 * slower through every corner.
 */
internal class InLap {
    private class Sample(val tMicros: Long, val kmh: Double, val along: Double)

    private val straight = ArrayDeque<Sample>()
    private var cooling = false
    private var pitLaneBelowKmh: Double? = null
    private var passesAtPace = 0
    private var passesOnLap = 0
    private var outOfPits = false
    private var backAtPace = false

    /** Nothing is to be said. */
    val quiet: Boolean get() = cooling || pitLaneBelowKmh != null

    /** The car is cooling down: its passes from here to the line are not driven at race pace. */
    val cruising: Boolean get() = cooling

    /** The last lap ended in the pit lane: its time is not said. */
    val inPitLane: Boolean get() = pitLaneBelowKmh != null

    /** This lap started in the pit lane (FBBD-520): its time is not said. */
    val outLap: Boolean get() = outOfPits

    /** On the out-lap, before a corner at race pace: its passes are not driven at race pace (FBBD-520). */
    val leavingPits: Boolean get() = outOfPits && !backAtPace

    /**
     * A lap ended with the car at [kmh]; [path] is the reference lap, if known. Returns whether the
     * lap ended in the pit lane.
     */
    fun onLapDone(kmh: Double, path: LapTrace?): Boolean {
        cooling = false
        passesAtPace = 0
        passesOnLap = 0
        backAtPace = false
        straight.clear()
        pitLaneBelowKmh = path?.let { it.speedsKmh.last() * PitLaneShare }?.takeIf { kmh < it }
        outOfPits = pitLaneBelowKmh != null
        return pitLaneBelowKmh != null
    }

    /**
     * A corner was driven in [timeMicros], its fastest time so far [bestMicros] (null if none): while
     * cooling down, [BackAtPacePasses] corners in a row near their best end it (FBBD-252).
     */
    fun onCornerPass(timeMicros: Long, bestMicros: Long?) {
        passesOnLap++
        val atPace = bestMicros != null && timeMicros <= bestMicros * BackAtPaceShare
        if (outOfPits && atPace) backAtPace = true
        if (!cooling) return
        passesAtPace = if (atPace) passesAtPace + 1 else 0
        if (passesAtPace >= BackAtPacePasses) {
            cooling = false
            passesAtPace = 0
            straight.clear()
        }
    }

    /** Out of the pit lane past the line (FBBD-520): far below race pace before the lap's first corner. */
    private fun outOfPitsAt(kmh: Double, along: Double, path: LapTrace) {
        if (passesOnLap == 0 && kmh < path.speedAt(along) * PitLaneShare) outOfPits = true
    }

    /** The car at [kmh] at [tMicros]; [along] the reference [path] while on a straight, else null. */
    fun update(tMicros: Long, kmh: Double, along: Double?, path: LapTrace?) {
        pitLaneBelowKmh?.let { if (kmh >= it) pitLaneBelowKmh = null }
        if (along == null || path == null) {
            straight.clear()
            return
        }
        outOfPitsAt(kmh, along, path)
        straight.addLast(Sample(tMicros, kmh, along))
        while (straight.size > 1 && tMicros - straight[1].tMicros >= LiftMicros) straight.removeFirst()
        val first = straight.first()
        if (tMicros - first.tMicros < LiftMicros) return
        val slowing = (first.kmh - kmh) / KmhPerMps / ((tMicros - first.tMicros) / MicrosPerSecond)
        val lifted = slowing >= LiftMps2 && slowing < CornerBrakingMps2 &&
            straight.zipWithNext().all { (a, b) -> b.kmh <= a.kmh + NoiseKmh }
        val referenceSlowed = path.speedAt(first.along) - path.speedAt(along) > ReferenceSlowerKmh
        val atPace = first.kmh >= path.speedAt(first.along) * AtPaceShare
        if (lifted && atPace && !referenceSlowed) cooling = true
    }
}
