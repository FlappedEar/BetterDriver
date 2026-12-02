@file:Suppress("MagicNumber") // Made-up roads.

package com.flappedear.betterdriver.analysis.sim

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** One piece of a made-up road: [meters] long, turning at [curvature] (1/m, positive left; 0 straight). */
class Piece(val meters: Double, val curvature: Double = 0.0)

/** A circle of [radius] m driven anticlockwise, a station about every [spacing] m. */
fun circle(radius: Double, spacing: Double = 2.0): SimPath {
    val n = (2 * PI * radius / spacing).roundToInt()
    return SimPath(
        DoubleArray(n) { radius * cos(2 * PI * it / n) },
        DoubleArray(n) { radius * sin(2 * PI * it / n) },
        closed = true,
    )
}

/**
 * The road of [pieces] one after the other from the origin heading east, a station every [spacing] m
 * (each piece's length is a whole number of them, so stations sit on the joins). [closed] leaves out
 * the last station, which is the first again.
 */
fun road(pieces: List<Piece>, spacing: Double = 2.0, closed: Boolean = false): SimPath {
    val xs = mutableListOf(0.0)
    val ys = mutableListOf(0.0)
    var x = 0.0
    var y = 0.0
    var heading = 0.0
    for (p in pieces) {
        val steps = (p.meters / spacing).roundToInt()
        val ds = p.meters / steps
        repeat(steps) {
            // The exact end of an arc (or line) of ds from here.
            if (p.curvature == 0.0) {
                x += ds * cos(heading)
                y += ds * sin(heading)
            } else {
                val turned = heading + p.curvature * ds
                x += (sin(turned) - sin(heading)) / p.curvature
                y -= (cos(turned) - cos(heading)) / p.curvature
                heading = turned
            }
            xs += x
            ys += y
        }
    }
    if (closed) {
        xs.removeAt(xs.size - 1)
        ys.removeAt(ys.size - 1)
    }
    return SimPath(xs.toDoubleArray(), ys.toDoubleArray(), closed)
}
