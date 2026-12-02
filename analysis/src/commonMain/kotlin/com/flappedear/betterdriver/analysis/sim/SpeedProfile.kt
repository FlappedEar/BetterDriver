package com.flappedear.betterdriver.analysis.sim

import com.flappedear.betterdriver.analysis.data.StandardGravity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** What holds the speed down at a station of a [SpeedProfile]. */
enum class SpeedLimit {
    /** The corner: all the side grip is used, ay = v²κ. */
    Corner,

    /** The engine: speeding up as hard as the envelope gives. */
    Drive,

    /** The brakes: slowing for what comes. */
    Brake,

    /** The top speed asked for ([SpeedOptions.topSpeedMps]) or the speed it started with. */
    Top,
}

/**
 * How a speed profile is worked out. [entryMps]: the speed at the first station of an open path
 * (null: as fast as the path allows there); a closed path has none, it runs at its steady state.
 * [exitMps]: the most the car may do at the last station of an open path (null: any speed).
 * [topSpeedMps]: no faster than this anywhere. [gradeRadians]: the road's slope at each station,
 * positive uphill, so gravity is not taken for braking or drive; null on the flat. [known]: corner
 * speeds already worked out for this car and top speed on a path of as many stations; a station
 * whose curvature is the same as there takes its speed from there, so a line changed in one place
 * is not worked out again everywhere.
 */
class SpeedOptions(
    val entryMps: Double? = null,
    val exitMps: Double? = null,
    val topSpeedMps: Double = DefaultTopSpeedMps,
    val gradeRadians: DoubleArray? = null,
    val known: CornerSpeeds? = null,
) {
    companion object {
        /** 360 km/h: no limit for a road car, and a finite speed for a straight line. */
        const val DefaultTopSpeedMps = 100.0
    }
}

/** The speed each corner of a path allows ([speedsMps]) with the curvature it was worked out for. */
class CornerSpeeds(val curvature: DoubleArray, val speedsMps: DoubleArray)

/**
 * The fastest the car can drive a [path]: its speed at each station ([speedsMps]), the time it
 * reaches each ([timesSeconds], from the first) and the whole time ([seconds]: once round a closed
 * path). [limits] says what holds each station's speed down. [entryExcessMps]: how much faster the
 * asked entry speed was than the car could have arrived with and still made the path; 0 when it fits.
 */
@Suppress("LongParameterList") // Each is one finding of the solver.
class SpeedProfile(
    val path: SimPath,
    val speedsMps: DoubleArray,
    val timesSeconds: DoubleArray,
    val seconds: Double,
    val limits: List<SpeedLimit>,
    val entryExcessMps: Double,
    /** What each station's corner alone allows, for [SpeedOptions.known] of a line like this one. */
    val corners: CornerSpeeds? = null,
) {
    /** The entry speed asked for can be driven. */
    val feasible: Boolean get() = entryExcessMps <= EntryToleranceMps && seconds.isFinite()

    /** Acceleration along the path over the stretch from station [i], m/s²: negative slowing. */
    fun alongMps2(i: Int): Double {
        val j = path.next(i)
        return (speedsMps[j] * speedsMps[j] - speedsMps[i] * speedsMps[i]) / (2 * path.lengths[i])
    }

    /** Acceleration across the path at station [i], m/s², positive to the left. */
    fun acrossMps2(i: Int): Double = speedsMps[i] * speedsMps[i] * path.curvature[i]

    /** The time from station [from] to station [to] (after it), seconds. */
    fun secondsBetween(from: Int, to: Int): Double = timesSeconds[to] - timesSeconds[from]

    companion object {
        /** An entry speed this much over what fits is the same speed: 0.05 m/s is 0.2 km/h, a GNSS speed's repeat. */
        const val EntryToleranceMps = 0.05
    }
}

/**
 * The speed profile of [path] for a car with [car]'s limits (FBBD-510): the quasi-steady-state lap
 * time method. At each station the corner allows the speed where all side grip is used, v²|κ| = ay.
 * From there the drive is carried forwards and the braking backwards with what the envelope leaves
 * along the path while the tyres also turn, v'² = v² + 2·a·ds over each stretch. The time is the sum
 * of ds / v̄, exact for an acceleration that is constant over a stretch. So the answer's resolution
 * is the path's spacing: a limit that changes inside a stretch is read at its ends.
 *
 * A closed path starts at its slowest corner and needs no entry speed. The passes are repeated
 * until a whole one changes nothing, since a car that cannot hold even the slowest corner's speed
 * (drag over drive) comes round to it slower than it left; a lap that has not settled in
 * [SettleLaps] passes is not a steady lap and has no time.
 */
fun speedProfile(path: SimPath, car: CarLimits, options: SpeedOptions = SpeedOptions()): SpeedProfile {
    val n = path.size
    require(options.gradeRadians == null || options.gradeRadians.size == n) { "one grade per station" }
    val known = options.known?.takeIf { it.curvature.size == n }
    val cornerMps = DoubleArray(n) {
        val k = path.curvature[it]
        if (known != null && known.curvature[it] == k) known.speedsMps[it] else cornerSpeed(car, k, options.topSpeedMps)
    }
    val v = cornerMps.copyOf()
    val limits = MutableList(n) { if (cornerMps[it] < options.topSpeedMps) SpeedLimit.Corner else SpeedLimit.Top }
    val start = if (path.closed) cornerMps.indices.minBy { cornerMps[it] } else 0
    if (!path.closed) {
        options.entryMps?.takeIf { it < v[0] }?.let {
            v[0] = it
            limits[0] = SpeedLimit.Top
        }
        options.exitMps?.takeIf { it < v[n - 1] }?.let {
            v[n - 1] = it
            limits[n - 1] = SpeedLimit.Brake
        }
    }
    val run = Run(path, car, options.gradeRadians, v, limits)
    val settled = run.settle(start)
    // An entry speed the corner or the braking after it cannot take was too fast to arrive with.
    val excess = if (path.closed) 0.0 else max(0.0, (options.entryMps ?: 0.0) - v[0])
    val times = DoubleArray(n)
    for (i in 1 until n) times[i] = times[i - 1] + stretchSeconds(path.lengths[i - 1], v[i - 1], v[i])
    val home = if (path.closed) stretchSeconds(path.lengths[n - 1], v[n - 1], v[0]) else 0.0
    val seconds = if (settled) times[n - 1] + home else Double.POSITIVE_INFINITY
    return SpeedProfile(path, v, times, seconds, limits, excess, CornerSpeeds(path.curvature, cornerMps))
}

/** The two passes over one profile's speeds. */
private class Run(
    private val path: SimPath,
    private val car: CarLimits,
    private val grade: DoubleArray?,
    private val v: DoubleArray,
    private val limits: MutableList<SpeedLimit>,
) {
    /** What gravity adds along the path at station [i], m/s²: negative uphill. */
    private fun gravity(i: Int) = grade?.let { -StandardGravity * sin(it[i]) } ?: 0.0

    /** Both passes from station [start], again until one changes nothing; false when [SettleLaps] were not enough. */
    fun settle(start: Int): Boolean {
        val n = path.size
        var laps = 0
        do {
            var changed = false
            // Forwards: no faster at the next station than the drive gets the car there.
            for (step in 0 until path.pieces) changed = forwards((start + step) % n) || changed
            // Backwards: no faster at a station than the brakes can take off before the next.
            for (step in 0 until path.pieces) {
                changed = backwards(if (path.closed) (start - 1 - step + 2 * n) % n else n - 2 - step) || changed
            }
        } while (changed && ++laps < SettleLaps)
        return laps < SettleLaps
    }

    /** From station [i] to the next with all the drive the corner at [i] leaves. */
    fun forwards(i: Int): Boolean {
        val j = path.next(i)
        val at = car.at(v[i])
        val across = v[i] * v[i] * path.curvature[i]
        val a = at.available(at.drive, across, at.lateral(path.curvature[i])) + gravity(i)
        val reached = sqrt(max(0.0, v[i] * v[i] + 2 * a * path.lengths[i]))
        val lower = reached < v[j] - SameSpeedMps
        if (lower) {
            v[j] = reached
            limits[j] = SpeedLimit.Drive
        }
        return lower
    }

    /** To station [i] from the next, slowing with all the braking the corner at the next leaves. */
    fun backwards(i: Int): Boolean {
        val j = path.next(i)
        val at = car.at(v[j])
        val across = v[j] * v[j] * path.curvature[j]
        val b = at.available(at.brake, across, at.lateral(path.curvature[j])) - gravity(j)
        val from = sqrt(max(0.0, v[j] * v[j] + 2 * b * path.lengths[i]))
        val lower = from < v[i] - SameSpeedMps
        if (lower) {
            v[i] = from
            limits[i] = SpeedLimit.Brake
        }
        return lower
    }
}

/** The time over [meters] from [from] m/s to [to] m/s at a constant acceleration; infinite for a car standing still. */
private fun stretchSeconds(meters: Double, from: Double, to: Double): Double =
    if (from + to > 0.0) 2 * meters / (from + to) else Double.POSITIVE_INFINITY

/**
 * The speed where a corner of [curvature] uses all the side grip, v² |κ| = ay(v), no more than
 * [top]. The limit may change with speed, steeply, so the speed is not repeated towards but
 * bracketed: the lowest of [CornerSpeedScan] equal steps up to [top] at which the corner asks more
 * than there is, then halved between that step and the one before, where there was enough. So the
 * answer is never over the limit, and is the lowest such speed the scan can tell apart.
 */
private fun cornerSpeed(car: CarLimits, curvature: Double, top: Double): Double {
    val k = abs(curvature)
    fun over(v: Double) = v * v * k > max(0.0, car.at(v).lateral(curvature))
    val steps = if (k < StraightCurvature) IntRange.EMPTY else 1..CornerSpeedScan
    val first = steps.firstOrNull { over(top * it / CornerSpeedScan) }
    var low = top * ((first ?: 1) - 1) / CornerSpeedScan
    var high = top * (first ?: 0) / CornerSpeedScan
    while (high - low > CornerSpeedMps) {
        val mid = (low + high) / 2
        if (over(mid)) high = mid else low = mid
    }
    return if (first == null) top else low
}

/** Speeds closer than this are the same: a station already at its corner's speed is not held by the drive. */
private const val SameSpeedMps = 1e-9

/** A corner wider than 100 km in radius is a straight. */
private const val StraightCurvature = 1e-5

/** The corner speed is found to a tenth of a millimetre per second. */
private const val CornerSpeedMps = 1e-4

/** The corner speed is looked for in steps of a 200th of the top speed: 0.5 m/s of 100, finer than a limit is known. */
private const val CornerSpeedScan = 200

/** A lap whose speeds still change after this many passes round is not settling. */
private const val SettleLaps = 50
