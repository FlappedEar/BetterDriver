package com.flappedear.betterdriver.analysis.sim

import kotlin.math.hypot

/**
 * One real drive along a [Corridor] with two ends, read at the corridor's stations (FBBD-513): where
 * the car was across the road ([offsets], metres left of the centre), how fast ([speedsMps]) and
 * when ([timesSeconds], on the recording's clock). The position is the car's own; nothing is moved
 * onto the centre line.
 */
class CorridorPass(val offsets: DoubleArray, val speedsMps: DoubleArray, val timesSeconds: DoubleArray) {
    val size: Int get() = offsets.size

    /** The time from station [from] to station [to]. */
    fun seconds(from: Int = 0, to: Int = size - 1): Double = timesSeconds[to] - timesSeconds[from]
}

/** Samples of one drive on one clock: time in seconds, metres east and north in the corridor's frame, speed in m/s. */
class DrivenSamples(val t: DoubleArray, val x: DoubleArray, val y: DoubleArray, val speedMps: DoubleArray) {
    init {
        require(t.size == x.size && t.size == y.size && t.size == speedMps.size) { "one of each per sample" }
    }

    val size: Int get() = t.size
}

/**
 * Every drive of [samples] through [corridor] (a stretch with two ends), each read at the corridor's
 * stations, in time order. A drive counts from where the car comes onto the first station from
 * before it, on or near the road, to the last station; one that leaves the road by more than
 * [ReachMeters], turns back, or loses its position for more than [maxGapSeconds] on the way is left
 * out (a pass with a hole in it is no measurement). Each sample is put on the nearest piece of the
 * centre line at or after the one before it, so a car that crosses its own path elsewhere on the
 * lap is not put there.
 */
@Suppress("CyclomaticComplexMethod") // One walk through the samples: read the drive on, or start one.
fun corridorPasses(
    corridor: Corridor,
    samples: DrivenSamples,
    maxGapSeconds: Double = DefaultMaxGapSeconds,
): List<CorridorPass> {
    require(!corridor.centre.closed) { "a pass is read on a stretch with two ends" }
    val passes = mutableListOf<CorridorPass>()
    var reading: PassReader? = null
    var before: Placed? = null
    for (k in 0 until samples.size) {
        val entry = place(corridor.centre, 0, samples, k)
        val r = reading
        if (r != null) {
            when (r.take(samples, k, maxGapSeconds)) {
                Reading.Done -> passes += r.pass()
                Reading.On -> Unit
                Reading.Lost -> Unit
            }
            if (!r.on) reading = null
        }
        // Onto the first station from before it, near the road: a new drive starts.
        val last = before
        val starts = last != null && enters(last, entry, maxGapSeconds) && corridor.near(0, entry.offset)
        if (reading == null && last != null && starts) {
            reading = PassReader(corridor, last).also { it.take(samples, k, maxGapSeconds) }
        }
        before = entry
    }
    return passes
}

/** Whether [entry], the sample after [last], is the first past the first station of a drive without a hole. */
private fun enters(last: Placed, entry: Placed, maxGapSeconds: Double): Boolean =
    entry.t - last.t <= maxGapSeconds && last.along < 0.0 && entry.along in 0.0..EntryMeters

/** Whether [offset] at [station] is on the road or within [ReachMeters] of it. */
private fun Corridor.near(station: Int, offset: Double): Boolean =
    offset <= left[station] + ReachMeters && offset >= -right[station] - ReachMeters

private enum class Reading { On, Done, Lost }

/** Reads one drive through [corridor] from the sample [before] its first station. */
private class PassReader(private val corridor: Corridor, private var before: Placed) {
    private val centre = corridor.centre
    private val n = centre.size
    private val offsets = DoubleArray(n)
    private val speeds = DoubleArray(n)
    private val times = DoubleArray(n)
    private var station = 0
    private var piece = 0

    /** Still reading: not done and not lost. */
    var on = true
        private set

    fun pass() = CorridorPass(offsets, speeds, times)

    fun take(samples: DrivenSamples, k: Int, maxGapSeconds: Double): Reading {
        piece = nearestPiece(centre, samples.x[k], samples.y[k], piece, minOf(n - 2, piece + SearchPieces))
        val now = place(centre, piece, samples, k)
        val last = before
        val whole = now.t - last.t <= maxGapSeconds && now.along > last.along - BackMeters &&
            corridor.near(minOf(piece + 1, n - 1), now.offset)
        // Stations between the sample before and this one are read on the line between the two.
        val forward = whole && now.along > last.along
        while (forward && station < n && centre.along[station] <= now.along) {
            val share = (centre.along[station] - last.along) / (now.along - last.along)
            offsets[station] = last.offset + (now.offset - last.offset) * share
            speeds[station] = last.speed + (now.speed - last.speed) * share
            times[station] = last.t + (now.t - last.t) * share
            station++
        }
        if (now.along > last.along) before = now
        on = whole && station < n
        return if (!whole) Reading.Lost else if (station == n) Reading.Done else Reading.On
    }
}

/** A sample on the centre line: metres along it, metres to its left, and the sample's time and speed. */
private class Placed(val along: Double, val offset: Double, val t: Double, val speed: Double)

/** Sample [k] on piece [piece] of [centre]; before the first station or past the last, on that piece's line run on. */
private fun place(centre: SimPath, piece: Int, samples: DrivenSamples, k: Int): Placed {
    val ax = centre.x[piece]
    val ay = centre.y[piece]
    val dx = centre.x[piece + 1] - ax
    val dy = centre.y[piece + 1] - ay
    val chord = hypot(dx, dy)
    val px = samples.x[k] - ax
    val py = samples.y[k] - ay
    val share = (px * dx + py * dy) / (chord * chord)
    val inside = if (piece == 0 || piece == centre.size - 2) share else share.coerceIn(0.0, 1.0)
    val across = (dx * py - dy * px) / chord
    return Placed(centre.along[piece] + inside * centre.lengths[piece], across, samples.t[k], samples.speedMps[k])
}

/** The piece of [centre] from [from] to [to] (pieces by their first station) nearest to the point. */
private fun nearestPiece(centre: SimPath, x: Double, y: Double, from: Int, to: Int): Int {
    var best = from
    var bestDistance = Double.POSITIVE_INFINITY
    for (i in from..to) {
        val dx = centre.x[i + 1] - centre.x[i]
        val dy = centre.y[i + 1] - centre.y[i]
        val share = (((x - centre.x[i]) * dx + (y - centre.y[i]) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
        val distance = hypot(x - centre.x[i] - share * dx, y - centre.y[i] - share * dy)
        if (distance < bestDistance) {
            bestDistance = distance
            best = i
        }
    }
    return best
}

/** A second without a position is a hole in a pass: at 10 Hz that is ten fixes lost. */
const val DefaultMaxGapSeconds = 1.0

/** A sample is looked for this many pieces ahead of the one before it: 120 m at 2 m stations, a second at 430 km/h. */
private const val SearchPieces = 60

/** A drive further than this off the road has left the stretch: wider than a run-off a pass comes back from. */
const val ReachMeters = 15.0

/** The first sample past the first station is within this of it: a second at 180 km/h. A later one joined elsewhere. */
private const val EntryMeters = 50.0

/** A fix may fall this far behind the one before it and still be the same drive: the receiver's noise at a crawl. */
private const val BackMeters = 3.0
