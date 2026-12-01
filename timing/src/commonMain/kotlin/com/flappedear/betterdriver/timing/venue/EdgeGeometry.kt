package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.Xy
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Where a point is against a corridor driven one way (FBBD-511): [alongMeters] from the start of the
 * edge to the nearest point of its centre line, and [lateralMeters] from there to the point, positive
 * to the left of travel. [leftMeters] and [rightMeters] are the surface's own edges at that place and
 * [headingX], [headingY] the unit direction of travel there (x east, y north).
 */
data class EdgeProjection(
    val alongMeters: Double,
    val lateralMeters: Double,
    val leftMeters: Double,
    val rightMeters: Double,
    val headingX: Double,
    val headingY: Double,
) {
    /** How far the point is beyond the surface's edge on its side, in metres; 0 on the surface. */
    val outsideMeters: Double
        get() = max(0.0, if (lateralMeters >= 0.0) lateralMeters - leftMeters else -lateralMeters - rightMeters)
}

/**
 * The geometry of one corridor in the order it is driven (FBBD-511): the stations of the centre line
 * from the start of the directed edge to its end, with the edges to the left and right of travel. For
 * an edge driven against its corridor the stations are reversed and left and right are swapped.
 */
@Suppress("TooManyFunctions") // One small question about the geometry each.
class EdgeGeometry internal constructor(
    private val xs: DoubleArray,
    private val ys: DoubleArray,
    private val lefts: DoubleArray,
    private val rights: DoubleArray,
) {
    private val along = DoubleArray(xs.size).also {
        for (i in 1 until xs.size) it[i] = it[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
    }

    /** The widest reach of the surface from the centre line, for [isNear]. */
    private val widest = max(lefts.max(), rights.max())
    private val minX = xs.min()
    private val maxX = xs.max()
    private val minY = ys.min()
    private val maxY = ys.max()

    /** How many stations the centre line has. */
    val stations: Int get() = xs.size

    val lengthMeters: Double get() = along[along.size - 1]

    /** Station [i] of the centre line. */
    fun station(i: Int): Xy = Xy(xs[i], ys[i])

    /** Metres from the start of the edge to station [i]. */
    fun alongAt(i: Int): Double = along[i]

    /** Metres from the centre line to the edge on the left of travel at station [i]. */
    fun leftAt(i: Int): Double = lefts[i]

    /** Metres from the centre line to the edge on the right of travel at station [i]. */
    fun rightAt(i: Int): Double = rights[i]

    /** The point of the centre line [alongMeters] from the start, kept within the edge. */
    fun pointAt(alongMeters: Double): Xy {
        val s = alongMeters.coerceIn(0.0, lengthMeters)
        val i = segmentAt(s)
        val f = fraction(i, s)
        return Xy(xs[i] + (xs[i + 1] - xs[i]) * f, ys[i] + (ys[i + 1] - ys[i]) * f)
    }

    /**
     * The nearest point of the centre line to [p] between [fromMeters] and [toMeters] along the edge
     * (the whole edge by default). The window is what keeps a car from jumping to another part of a
     * corridor that passes close by.
     */
    fun project(p: Xy, fromMeters: Double = 0.0, toMeters: Double = lengthMeters): EdgeProjection {
        val lo = fromMeters.coerceIn(0.0, lengthMeters)
        val hi = toMeters.coerceIn(lo, lengthMeters)
        var i = segmentAt(lo)
        var best = i
        var bestAlong = lo
        var bestSquare = Double.MAX_VALUE
        while (i < xs.size - 1 && along[i] <= hi) {
            val s = nearestOn(i, p, lo, hi)
            val f = fraction(i, s)
            val dx = p.x - (xs[i] + (xs[i + 1] - xs[i]) * f)
            val dy = p.y - (ys[i] + (ys[i + 1] - ys[i]) * f)
            val square = dx * dx + dy * dy
            if (square < bestSquare) {
                bestSquare = square
                bestAlong = s
                best = i
            }
            i++
        }
        return projection(best, bestAlong, p)
    }

    /** Whether [p] is within [reachMeters] of the box around the surface: a quick no before [project]. */
    internal fun isNear(p: Xy, reachMeters: Double): Boolean {
        val reach = reachMeters + widest
        return p.x >= minX - reach && p.x <= maxX + reach && p.y >= minY - reach && p.y <= maxY + reach
    }

    /** The same corridor driven the other way. */
    internal fun reversed(): EdgeGeometry =
        EdgeGeometry(xs.reversedArray(), ys.reversedArray(), rights.reversedArray(), lefts.reversedArray())

    /** The segment [alongMeters] lies on: the last station at or before it, never the final one. */
    private fun segmentAt(alongMeters: Double): Int {
        var low = 0
        var high = along.size - 2
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (along[mid] <= alongMeters) low = mid else high = mid - 1
        }
        return low
    }

    private fun fraction(i: Int, s: Double): Double {
        val length = along[i + 1] - along[i]
        return if (length > 0.0) ((s - along[i]) / length).coerceIn(0.0, 1.0) else 0.0
    }

    /** Metres along the edge of the point of segment [i] nearest to [p], within [lo]..[hi]. */
    private fun nearestOn(i: Int, p: Xy, lo: Double, hi: Double): Double {
        val length = along[i + 1] - along[i]
        val onSegment = if (length > 0.0) {
            ((p.x - xs[i]) * (xs[i + 1] - xs[i]) + (p.y - ys[i]) * (ys[i + 1] - ys[i])) / length
        } else {
            0.0
        }
        return (along[i] + onSegment).coerceIn(max(lo, along[i]), max(max(lo, along[i]), min(hi, along[i + 1])))
    }

    private fun projection(i: Int, s: Double, p: Xy): EdgeProjection {
        val length = along[i + 1] - along[i]
        val f = fraction(i, s)
        val hx = if (length > 0.0) (xs[i + 1] - xs[i]) / length else 1.0
        val hy = if (length > 0.0) (ys[i + 1] - ys[i]) / length else 0.0
        val dx = p.x - (xs[i] + (xs[i + 1] - xs[i]) * f)
        val dy = p.y - (ys[i] + (ys[i + 1] - ys[i]) * f)
        // The whole distance to the foot, signed by the side: right on the outside of a bend too,
        // where the nearest point is a station and not square to either segment.
        val distance = sqrt(dx * dx + dy * dy)
        val lateral = if (hx * dy - hy * dx >= 0.0) distance else -distance
        return EdgeProjection(
            alongMeters = s,
            lateralMeters = lateral,
            leftMeters = lefts[i] + (lefts[i + 1] - lefts[i]) * f,
            rightMeters = rights[i] + (rights[i + 1] - rights[i]) * f,
            headingX = hx,
            headingY = hy,
        )
    }
}
