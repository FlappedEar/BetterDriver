package com.flappedear.betterdriver.analysis.sim

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

// The model line (FBBD-509, Confluence "Model line"): what the car could do on a line nobody has
// driven yet. Until now every target was a pass the driver drove (LineAnalysis); a line worked out
// from the track's own geometry needs its own speed, so this package simulates one: a path
// (SimPath), what the car can do at each speed (GgvEnvelope) and the fastest speed profile the two
// allow (speedProfile). It knows nothing of sessions, laps or the coach.

/**
 * A line on the ground as stations, in metres east ([x]) and north ([y]) of any origin, in driving
 * order. [closed]: the last station joins the first (a lap); otherwise it is a stretch with two ends.
 * Stations want to be evenly spaced and a few metres apart: the curvature at a station is that of
 * the circle through it and its two neighbours, so noise in the positions shorter than the spacing
 * becomes curvature.
 */
class SimPath(val x: DoubleArray, val y: DoubleArray, val closed: Boolean) {
    init {
        require(x.size == y.size) { "a path has as many x as y: ${x.size} and ${y.size}" }
        require(x.size >= MinStations) { "a path needs at least $MinStations stations, not ${x.size}" }
        require(x.all { it.isFinite() } && y.all { it.isFinite() }) { "a path's stations must be finite" }
    }

    val size: Int get() = x.size

    /** Stretches between stations: one per station on a closed path (the last back to the first), else one fewer. */
    val pieces: Int get() = if (closed) size else size - 1

    /**
     * The curvature at each station, 1/m, positive turning left: the circle through the station and
     * its neighbours (Menger). The two ends of an open path take their neighbour's.
     */
    val curvature: DoubleArray = DoubleArray(size).also { k ->
        for (i in 0 until size) {
            if (!closed && (i == 0 || i == size - 1)) continue
            k[i] = menger(i)
        }
        if (!closed) {
            k[0] = k[1]
            k[size - 1] = k[size - 2]
        }
    }

    /**
     * The length of each stretch, metres, from station i to the next: the arc of the circle with
     * the mean curvature of its two ends, not the chord, so a circle's length is right whatever the
     * spacing (a chord is short by (spacing / radius)² / 24 of itself).
     */
    val lengths: DoubleArray = DoubleArray(pieces) { i ->
        val j = next(i)
        val chord = hypot(x[j] - x[i], y[j] - y[i])
        require(chord > 0.0) { "stations $i and $j of a path are in the same place" }
        val k = (abs(curvature[i]) + abs(curvature[j])) / 2
        val half = k * chord / 2
        if (half < StraightHalfAngle || half >= 1.0) chord else 2 * asin(half) / k
    }

    /** The distance driven to reach each station from the first, metres. */
    val along: DoubleArray = DoubleArray(size).also { s ->
        for (i in 1 until size) s[i] = s[i - 1] + lengths[i - 1]
    }

    /** The whole length, metres: once round a closed path. */
    val length: Double = lengths.sum()

    /** The direction of travel at each station, radians anticlockwise from east. */
    val heading: DoubleArray = DoubleArray(size) { i ->
        val a = if (closed || i > 0) previous(i) else i
        val b = if (closed || i < size - 1) next(i) else i
        atan2(y[b] - y[a], x[b] - x[a])
    }

    /** The station after [i]; the first after the last of a closed path. */
    fun next(i: Int): Int = if (i == size - 1) 0 else i + 1

    /** The station before [i]; the last before the first of a closed path. */
    fun previous(i: Int): Int = if (i == 0) size - 1 else i - 1

    private fun menger(i: Int): Double {
        val a = previous(i)
        val c = next(i)
        val abx = x[i] - x[a]
        val aby = y[i] - y[a]
        val bcx = x[c] - x[i]
        val bcy = y[c] - y[i]
        val acx = x[c] - x[a]
        val acy = y[c] - y[a]
        val cross = abx * bcy - aby * bcx
        val product = sqrt((abx * abx + aby * aby) * (bcx * bcx + bcy * bcy) * (acx * acx + acy * acy))
        return if (product == 0.0) 0.0 else 2 * cross / product
    }

    companion object {
        /** Three stations make the first circle. */
        const val MinStations = 3

        /** Below this half angle a stretch is straight: chord and arc differ by less than 1e-13 of themselves. */
        private const val StraightHalfAngle = 1e-6
    }
}
