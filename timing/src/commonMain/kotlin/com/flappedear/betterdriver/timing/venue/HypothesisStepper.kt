package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.Xy
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Up to this many sigmas a miss costs its square, beyond it the cost only grows in a straight line:
 * a car far off every corridor still prefers the nearest one, but one wild fix does not end a
 * hypothesis.
 */
internal const val HuberSigmas = 3.0

/**
 * The car is beside its corridor, not on it, when a fix is this many sigmas beyond the surface's
 * edge: noise alone does that once in a thousand fixes at the very edge.
 */
internal const val DetourSigmas = 3.0

/** The car is back on the corridor when a fix is within this many sigmas of the surface's edge. */
internal const val RejoinSigmas = 1.0

/** A detour counts from the second fix in a row beside the corridor; a single one is noise. */
internal const val DetourConfirmFixes = 2

/** A detour mutes this much of the corridor before and after it: where the car turned off and came back. */
internal const val DetourPadMeters = 10.0

/**
 * A hypothesis that has driven this far beside its corridor is given up: no chicane or escape road
 * is longer, so the car is somewhere the corridor does not lead.
 */
internal const val MaxDetourMeters = 300.0

/** A car this far beyond the edge is not on that corridor: past any gravel trap or run-off. */
internal const val MaxOutsideMeters = 80.0

/** Falling back behind the farthest place reached is free up to this many sigmas: noise along the track. */
internal const val BackwardFreeSigmas = 3.0

/** A course up to this far off the corridor's direction is free: a slide, a wide line, a hairpin's lagging course. */
internal const val DirectionFreeRadians = PI / 4

/** One sigma of the course against the corridor beyond the free angle; straight against the edge costs 20. */
internal const val DirectionSigmaRadians = PI / 6

/** The search window ahead is the distance driven times this: a chord is shorter than the road round a bend. */
internal const val AheadStretch = 1.5

/** The search window reaches this many sigmas of the fix further, ahead and behind. */
internal const val WindowSigmas = 3.0

/** And this many metres on top, for stations a few metres apart. */
internal const val WindowSlackMeters = 3.0

/** One fix may carry a hypothesis over this many nodes: enough for short links after a few missed fixes. */
internal const val MaxHops = 4

/** A new hypothesis is started on a corridor when the fix is within this many sigmas of its surface. */
internal const val SeedSigmas = 2.0

/** A new hypothesis is not started this close along the same edge to one that is already there. */
internal const val SeedApartMeters = 30.0

/** The end of an edge is reached when the nearest point is within this of it, metres. */
private const val EndEpsilonMeters = 1e-6

/**
 * One fix as every hypothesis sees it (FBBD-511): the position [p] in the venue's metres, its
 * [accuracy] (one sigma), how much the fix counts ([weight]), how far along an edge it may be looked
 * for ([ahead], [back]) and how the car moves ([motion]).
 */
internal class FixContext(
    val p: Xy,
    val accuracy: Double,
    val weight: Double,
    val ahead: Double,
    val back: Double,
    val motion: FixMotion,
)

/**
 * How a hypothesis may go on past the end of its edge: [budget] metres of search window are left, the
 * fix must be within [within] metres of the next edge's centre line, and this is hop number [hop].
 */
private class Onward(val budget: Double, val within: Double, val hop: Int)

/**
 * Moves hypotheses on by one fix and starts new ones (FBBD-511).
 *
 * A fix costs a hypothesis three things. Being beyond the surface's edge: nothing on the surface, then
 * ((distance beyond the edge) / sigma) squared with sigma squared the fix's accuracy squared plus the
 * corridor's. Driving against the edge: the angle between the car's course and the corridor beyond
 * [DirectionFreeRadians]. Going backwards: metres behind the farthest place reached on the edge. The
 * fix is only looked for a short way ahead of where the hypothesis was, as far as the car can have
 * driven, so a hypothesis cannot jump to another part of a corridor that comes close.
 */
internal class HypothesisStepper(private val graph: VenueGraph, private val book: WalkBook) {

    /**
     * Moves [h] to the fix and adds what becomes of it to [out]: itself, moved along its edge, and a
     * copy on every edge that goes on from the end of it. Past the end only the copies are left.
     * Before the end, with the node in reach, a copy is made only on an edge the fix is at least as
     * near to as to its own: a car that turns off sharply at a junction never passes the end of the
     * edge it came on. Nothing is added when the car has been beside the corridor for too long.
     */
    fun advance(h: Hypothesis, fix: FixContext, out: MutableList<Hypothesis>) {
        val geometry = graph.geometryAt(h.edge)
        val reach = h.along + fix.ahead
        val found = geometry.project(fix.p, h.along - fix.back, reach)
        val budget = reach - geometry.lengthMeters
        if (pastEnd(h.edge, found, reach)) {
            branch(h, Onward(budget, Double.MAX_VALUE, 1), fix, out)
        } else {
            if (budget > 0.0) branch(h, Onward(budget, abs(found.lateralMeters), 1), fix, out)
            if (place(h, found, fix)) out.add(h)
        }
    }

    /**
     * Starts a hypothesis, at [baseCost], on every directed edge whose surface the fix is on or next
     * to and that has none near that place yet: the start of a drive, the place found again after a
     * gap, a car that came onto a corridor across the grass.
     */
    fun seed(fix: FixContext, baseCost: Double, out: MutableList<Hypothesis>) {
        for (edge in 0 until graph.edgeCount) {
            val sigma = sigma(edge, fix)
            val geometry = graph.geometryAt(edge)
            if (!graph.isAllowed(edge) || !geometry.isNear(fix.p, SeedSigmas * sigma)) continue
            val found = geometry.project(fix.p)
            val taken = out.any { it.edge == edge && abs(it.along - found.alongMeters) < SeedApartMeters }
            if (found.outsideMeters <= SeedSigmas * sigma && !taken) {
                val seed = Hypothesis(book.start(edge), baseCost)
                place(seed, found, fix)
                out.add(seed)
            }
        }
    }

    private fun pastEnd(edge: Int, found: EdgeProjection, reach: Double): Boolean {
        val length = graph.geometryAt(edge).lengthMeters
        return reach > length && found.alongMeters >= length - EndEpsilonMeters && graph.nextAt(edge).isNotEmpty()
    }

    /** [h] is at the end of its edge with some of the window left: tries the ways on. */
    private fun branch(h: Hypothesis, way: Onward, fix: FixContext, out: MutableList<Hypothesis>) {
        for (onward in graph.nextAt(h.edge)) {
            val found = graph.geometryAt(onward).project(fix.p, 0.0, way.budget)
            if (abs(found.lateralMeters) > way.within) continue
            val child = h.entering(book.extend(h.walk, onward))
            if (way.hop < MaxHops && pastEnd(onward, found, way.budget)) {
                val further = way.budget - graph.geometryAt(onward).lengthMeters
                branch(child, Onward(further, way.within, way.hop + 1), fix, out)
            } else if (place(child, found, fix)) {
                out.add(child)
            }
        }
    }

    /** Puts [h] at [found] and charges it for the fix; false when the hypothesis is given up. */
    private fun place(h: Hypothesis, found: EdgeProjection, fix: FixContext): Boolean {
        val sigma = sigma(h.edge, fix)
        val cameFrom = h.along
        val behind = max(0.0, h.highWater - found.alongMeters - BackwardFreeSigmas * sigma)
        h.lastCost = huber(found.outsideMeters / sigma) + huber(behind / sigma) + directionCost(found, fix.motion)
        h.cost += h.lastCost * fix.weight
        h.along = found.alongMeters
        h.highWater = max(h.highWater, h.along)
        h.lateral = found.lateralMeters
        h.outside = found.outsideMeters
        val share = if (h.lateral >= 0.0) h.lateral / found.leftMeters else h.lateral / found.rightMeters
        h.offCentre += min(share * share, 1.0) * fix.weight
        followDetour(h, cameFrom, sigma, fix.motion.odometer)
        val tooLong = h.offFixes > 0 && fix.motion.odometer - h.offOdometer > MaxDetourMeters
        return !tooLong && h.outside <= MaxOutsideMeters
    }

    /** Keeps track of the car leaving the corridor sideways and coming back onto it. */
    private fun followDetour(h: Hypothesis, cameFrom: Double, sigma: Double, odometer: Double) {
        if (h.outside > DetourSigmas * sigma) {
            if (h.offFixes == 0) {
                h.offEdge = h.edge
                h.offAlong = cameFrom
                h.offOdometer = odometer
            }
            h.offFixes++
        } else if (h.offFixes > 0 && h.outside <= RejoinSigmas * sigma) {
            if (h.offFixes >= DetourConfirmFixes) h.zones = h.zones + detourZones(h)
            h.offFixes = 0
        }
    }

    /** The stretch the car was beside: on one corridor, or to the end of one and from the start of the next. */
    private fun detourZones(h: Hypothesis): List<MutedZone> = if (h.offEdge == h.edge) {
        listOf(detourZone(h.edge, h.offAlong, h.along))
    } else {
        listOf(
            detourZone(h.offEdge, h.offAlong, graph.geometryAt(h.offEdge).lengthMeters),
            detourZone(h.edge, 0.0, h.along),
        )
    }

    private fun detourZone(edge: Int, fromAlong: Double, toAlong: Double): MutedZone {
        val length = graph.geometryAt(edge).lengthMeters
        val a = graph.corridorMeters(edge, min(fromAlong, toAlong) - DetourPadMeters)
        val b = graph.corridorMeters(edge, max(fromAlong, toAlong) + DetourPadMeters)
        return MutedZone(
            graph.corridorAt(edge).id,
            min(a, b).coerceIn(0.0, length),
            max(a, b).coerceIn(0.0, length),
            MuteReason.Detour,
        )
    }

    private fun sigma(edge: Int, fix: FixContext): Double {
        val corridor = graph.corridorAt(edge).accuracyMeters
        return sqrt(fix.accuracy * fix.accuracy + corridor * corridor)
    }

}

private val FreeCosine = cos(DirectionFreeRadians)

/** What driving at an angle to the corridor costs: nothing without a course or within the free angle. */
private fun directionCost(found: EdgeProjection, motion: FixMotion): Double {
    val along = if (motion.hasCourse) found.headingX * motion.courseX + found.headingY * motion.courseY else 1.0
    return if (along >= FreeCosine) {
        0.0
    } else {
        val z = (acos(along.coerceIn(-1.0, 1.0)) - DirectionFreeRadians) / DirectionSigmaRadians
        z * z
    }
}

/** The cost of a miss of [z] sigmas: its square up to [HuberSigmas], a straight line beyond. */
private fun huber(z: Double): Double = if (z <= HuberSigmas) z * z else HuberSigmas * (2 * z - HuberSigmas)
