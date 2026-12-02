package com.flappedear.betterdriver.analysis.sim

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A stretch of track surface (FBBD-513): its [centre] line and, at each of its stations, how far the
 * surface's own edges are to the [left] and [right] of it, metres, both positive. These are the
 * track's edges from the venue map, not the width a driver happened to use (the line plan's road band).
 * A line on it is an offset from the centre at each station, positive to the left of travel.
 */
class Corridor(val centre: SimPath, val left: DoubleArray, val right: DoubleArray) {
    init {
        require(left.size == centre.size && right.size == centre.size) { "one left and one right edge per station" }
        require(left.all { it >= 0.0 } && right.all { it >= 0.0 }) { "edges are distances from the centre line" }
    }

    val size: Int get() = centre.size

    /** The line [offsets] metres to the left of the centre at each station; open or closed as the corridor is. */
    fun line(offsets: DoubleArray): SimPath {
        require(offsets.size == size) { "one offset per station" }
        return SimPath(
            DoubleArray(size) { centre.x[it] - offsets[it] * sin(centre.heading[it]) },
            DoubleArray(size) { centre.y[it] + offsets[it] * cos(centre.heading[it]) },
            centre.closed,
        )
    }

    /**
     * The [count] stations from station [from] on as a corridor with two ends; on a lap it runs on
     * over the start, so a complex of corners across the line is one stretch like any other.
     */
    fun stretch(from: Int, count: Int): Corridor {
        require(count >= SimPath.MinStations && (centre.closed || from + count <= size)) { "no such stretch" }
        require(count <= size) { "a stretch is no longer than its corridor" }
        fun pick(of: DoubleArray) = DoubleArray(count) { of[(from + it) % size] }
        return Corridor(SimPath(pick(centre.x), pick(centre.y), closed = false), pick(left), pick(right))
    }

    /**
     * How far a car's middle may go at each station: the edges less [marginMeters] (half the car, the
     * map's and the receiver's error, the spread of the driver's own placing). Right is negative.
     * Where the margin is more than the road, the centre line is all that is left.
     */
    fun room(marginMeters: Double): LineRoom = LineRoom(
        DoubleArray(size) { min(0.0, -(right[it] - marginMeters)) },
        DoubleArray(size) { max(0.0, left[it] - marginMeters) },
    )
}

/** The offsets a line may take at each station: from [lowest] (to the right, negative) to [highest]. */
class LineRoom(val lowest: DoubleArray, val highest: DoubleArray) {
    /**
     * The same room, opened where [driven] is outside it: the driver has been there, so it is road
     * he uses, whatever the margin says.
     */
    fun including(driven: DoubleArray): LineRoom = LineRoom(
        DoubleArray(lowest.size) { min(lowest[it], driven[it]) },
        DoubleArray(highest.size) { max(highest[it], driven[it]) },
    )

    fun holds(offsets: DoubleArray, slackMeters: Double = 1e-9): Boolean =
        offsets.indices.all { offsets[it] >= lowest[it] - slackMeters && offsets[it] <= highest[it] + slackMeters }
}
