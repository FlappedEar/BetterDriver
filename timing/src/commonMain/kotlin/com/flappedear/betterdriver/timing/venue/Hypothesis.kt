package com.flappedear.betterdriver.timing.venue

/**
 * One way the fixes so far can be read (FBBD-511): the [walk] through the graph, the place on its
 * current edge and how badly the fixes fit it ([cost], lower is better). The [LayoutMatcher] keeps
 * several until the fixes tell them apart. Changed in place from fix to fix; a branch at a node is a
 * copy ([entering]).
 */
internal class Hypothesis(val walk: Walk, var cost: Double) {
    /** The edge the car is on, as an index of the [VenueGraph]. */
    val edge: Int = walk.edge

    /** Metres from the start of [edge]. */
    var along = 0.0

    /** The farthest along [edge] the car has been: falling back behind it is driving backwards. */
    var highWater = 0.0

    /** The car's real offset from the centre line, positive left of travel, metres. */
    var lateral = 0.0

    /** Metres beyond the surface's edge, 0 on it. */
    var outside = 0.0

    /**
     * How far from the centre line the car has lately been, as a share of the half width, squared and
     * faded like [cost]. It costs nothing; it only says which of two hypotheses that fit equally well
     * the car is shown on ([CentreWeight]).
     */
    var offCentre = 0.0

    /** What the last fix alone cost. */
    var lastCost = 0.0

    /** How many fixes in a row the car has been clearly beside the corridor; 0 on it. */
    var offFixes = 0

    /** The edge the car left, where along it, and the distance driven by then; only while [offFixes] > 0. */
    var offEdge = -1
    var offAlong = 0.0
    var offOdometer = 0.0

    /** The detours this hypothesis has seen the car make and come back from. */
    var zones: List<MutedZone> = emptyList()

    /** This hypothesis gone on to the start of the next edge, [onward]. */
    fun entering(onward: Walk): Hypothesis {
        val child = Hypothesis(onward, cost)
        child.offCentre = offCentre
        child.offFixes = offFixes
        child.offEdge = offEdge
        child.offAlong = offAlong
        child.offOdometer = offOdometer
        child.zones = zones
        return child
    }
}
