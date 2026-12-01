package com.flappedear.betterdriver.analysis.sim

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * One smooth move of a line across the road (FBBD-513): [meters] to the left (negative: right) at
 * station [station], fading to nothing [halfStations] stations either side as half a cosine wave, so
 * the line leaves and rejoins the one it changes at the same place and in the same direction.
 */
data class LineBump(val station: Int, val halfStations: Int, val meters: Double) {
    fun at(i: Int): Double {
        val away = abs(i - station)
        return if (away >= halfStations) 0.0 else meters * (1 + cos(PI * away / halfStations)) / 2
    }
}

/**
 * The stations of a stretch a search works on (FBBD-513). The line may change from [from] to
 * [gate], the common gate after the complex, where every variant is back on the driver's line in
 * place and direction. Variants are timed on to [horizon], at or after the gate: where they reach
 * the gate at different speeds, the difference is still being paid out on the drive after it, and
 * only at the next corner's slowest point are they in the same state again.
 */
class SearchSpan(val from: Int, val gate: Int, val horizon: Int) {
    init {
        require(from >= 0 && gate > from && horizon >= gate) { "a span runs from its start to its gate to its horizon" }
    }
}

/**
 * How lines are searched. Bumps are tried every [spacingMeters], [halfWidthsMeters] long either
 * side and [stepsMeters] high, largest first. A change of less than [minGainSeconds] is none.
 * [maxJerkMps3]: how fast the side force may change along a variant, unless the driver's own line
 * already changes it faster. [singleStepMeters] and [singleMaxMeters]: one change asked of a driver
 * is a multiple of the step, no more than the most. [carMeters]: every line is driven with its
 * positions averaged over this length, since a car cannot follow a bend shorter than itself and a
 * line read to the centimetre would be timed by ripples no car feels.
 */
@Suppress("LongParameterList") // Each is one setting of the search.
class LineSearchOptions(
    val spacingMeters: Double = 10.0,
    val halfWidthsMeters: List<Double> = DefaultHalfWidthsMeters,
    val stepsMeters: List<Double> = DefaultStepsMeters,
    val minGainSeconds: Double = 0.002,
    val maxSweeps: Int = 60,
    val maxJerkMps3: Double = 20.0,
    val singleStepMeters: Double = 0.5,
    val singleMaxMeters: Double = 4.0,
    val carMeters: Double = 8.0,
)

/** From a short flick of the wheel to a move that takes a whole corner. */
private val DefaultHalfWidthsMeters = listOf(16.0, 24.0, 32.0, 48.0, 64.0)

/** From a car's width to what a driver can still place. */
private val DefaultStepsMeters = listOf(2.0, 1.0, 0.5)

/** A line driven by the model from a span's start to its horizon. */
class LineDrive(val offsets: DoubleArray, val path: SimPath, val profile: SpeedProfile, val drivable: Boolean) {
    /** The time from the span's start to its horizon; infinite for a line that cannot be driven. */
    val seconds: Double get() = if (drivable) profile.seconds else Double.POSITIVE_INFINITY
}

/**
 * One change a driver can make: [bump] on his own line, worth [gainSeconds] to the horizon when done
 * in full, [halfGainSeconds] when done by half and [overGainSeconds] when overdone by half (as far
 * as the road allows), so a change that only pays when hit exactly shows. [coarseGainSeconds] is
 * the gain with every line averaged over twice the car's length: a change whose worth turns on how
 * finely the line is read is a finding about the model, not about the track.
 */
class SingleChange(
    val bump: LineBump,
    val seconds: Double,
    val gainSeconds: Double,
    val halfGainSeconds: Double,
    val overGainSeconds: Double,
    val coarseGainSeconds: Double,
) {
    /** What to count on: the least of doing it in full, overdoing it and reading the line coarsely. */
    val cautiousGainSeconds: Double get() = min(gainSeconds, min(overGainSeconds, coarseGainSeconds))

    /** Worth something done in full, by half, overdone and read coarsely. */
    val robust: Boolean
        get() = gainSeconds > 0.0 && halfGainSeconds > 0.0 && overGainSeconds > 0.0 && coarseGainSeconds > 0.0
}

/**
 * Searches the lines of one complex (FBBD-513) on [corridor], a stretch with two ends, for a car
 * with [car]'s limits arriving at [span]'s start at [entryMps] on the line [base] (the driver's
 * own). Every variant starts where and as the driver does, stays inside [room], is back on [base]
 * at the gate and gets its own speed profile; the time to the horizon is what is compared.
 */
@Suppress("LongParameterList", "TooManyFunctions") // What a search is given; and one search, start to answer.
class LineSearch(
    private val corridor: Corridor,
    private val span: SearchSpan,
    private val car: CarLimits,
    entryMps: Double,
    private val room: LineRoom,
    private val base: DoubleArray,
    private val options: LineSearchOptions = LineSearchOptions(),
) {
    init {
        require(!corridor.centre.closed && span.horizon < corridor.size) { "a search runs on a stretch with two ends" }
        require(base.size == corridor.size) { "one offset per station" }
    }

    private val stationMeters = corridor.centre.length / (corridor.size - 1)
    private val carStations = max(1, (options.carMeters / stationMeters / 2).roundToInt())

    /** The corner speeds of the driver's own line: a variant differs from it only round its change. */
    private val baseCorners: CornerSpeeds?

    /** The speed every variant starts with: the driver's, or what the car's limits let his own line start with. */
    val entryMps: Double

    init {
        val first = speedProfile(path(base), car, SpeedOptions(entryMps = entryMps))
        baseCorners = first.corners
        this.entryMps = first.speedsMps.first()
    }

    /** The side force along the driver's own line changes this fast at most; a variant may too. */
    private val jerkLimit = max(options.maxJerkMps3, jerk(profile(path(base), this.entryMps)))

    /** The driver's own line as the model drives it. */
    val baseDrive: LineDrive = drive(base)

    /** Every bump the search may try, without its height: the centre station and half width. */
    private val places: List<Pair<Int, Int>> = options.halfWidthsMeters.flatMap { meters ->
        val half = max(2, (meters / stationMeters).roundToInt())
        val every = max(1, (options.spacingMeters / stationMeters).roundToInt())
        (span.from + half..span.gate - half step every).map { it to half }
    }

    private fun path(offsets: DoubleArray, carStations: Int = this.carStations): SimPath {
        val centre = corridor.centre
        val n = span.horizon - span.from + 1
        val x = DoubleArray(n) { i -> (span.from + i).let { centre.x[it] - offsets[it] * sin(centre.heading[it]) } }
        val y = DoubleArray(n) { i -> (span.from + i).let { centre.y[it] + offsets[it] * cos(centre.heading[it]) } }
        fun car(of: DoubleArray) = averaged(averaged(of, carStations), carStations)
        return SimPath(car(x), car(y), closed = false)
    }

    private fun profile(path: SimPath, entry: Double) =
        speedProfile(path, car, SpeedOptions(entryMps = entry, known = baseCorners))

    /**
     * The fastest change of side force along [profile], m/s³, taken over [JerkSeconds] at a time: a
     * car takes about that long to answer the wheel, and a change read from one station to the next
     * is mostly how the stations fall on a bend's start.
     */
    private fun jerk(profile: SpeedProfile): Double {
        val t = profile.timesSeconds
        var most = 0.0
        var ahead = 0
        for (i in t.indices) {
            while (ahead < t.size - 1 && t[ahead] - t[i] < JerkSeconds) ahead++
            val dt = t[ahead] - t[i]
            if (dt >= JerkSeconds) most = max(most, abs(profile.acrossMps2(ahead) - profile.acrossMps2(i)) / dt)
        }
        return most
    }

    /**
     * The line [offsets] as the model drives it. Drivable: the car can start it at the entry speed,
     * it stays in the room, and its side force changes no faster than allowed.
     */
    fun drive(offsets: DoubleArray): LineDrive {
        val path = path(offsets)
        val profile = profile(path, entryMps)
        val ok = profile.feasible && room.holds(offsets, RoomSlackMeters) && jerk(profile) <= jerkLimit * JerkSlack
        return LineDrive(offsets, path, profile, ok)
    }

    /** [offsets] with [bump] added, lower where the room is less than it asks; null when under a tenth is left. */
    private fun moved(offsets: DoubleArray, bump: LineBump): DoubleArray? {
        var share = 1.0
        for (i in bump.station - bump.halfStations + 1 until bump.station + bump.halfStations) {
            val add = bump.at(i)
            val free = if (add > 0) room.highest[i] - offsets[i] else offsets[i] - room.lowest[i]
            if (abs(add) > free) share = min(share, max(0.0, free) / abs(add))
        }
        return if (share < MinBumpShare) null else DoubleArray(offsets.size) { offsets[it] + share * bump.at(it) }
    }

    /**
     * The best line found from [start] by adding one bump at a time, each the one that lowers [cost]
     * most, until none lowers it by [least].
     */
    private fun descend(start: DoubleArray, least: Double, cost: (DoubleArray) -> Double): DoubleArray {
        var line = start
        var now = cost(line)
        repeat(options.maxSweeps) {
            var best: DoubleArray? = null
            var bestCost = now - least
            for ((station, half) in places) for (step in options.stepsMeters) for (sign in Signs) {
                val tried = moved(line, LineBump(station, half, sign * step)) ?: continue
                val c = cost(tried)
                if (c < bestCost) {
                    bestCost = c
                    best = tried
                }
            }
            line = best ?: return line
            now = bestCost
        }
        return line
    }

    /** The fastest line found from [start]. */
    fun fastest(start: DoubleArray): LineDrive = drive(descend(start, options.minGainSeconds) { drive(it).seconds })

    /** The line of least bending from [start] between the span's start and its gate: a second place to search from. */
    fun smoothest(start: DoubleArray): DoubleArray = descend(start, 0.0) { offsets ->
        val path = path(offsets)
        (0..span.gate - span.from).sumOf { path.curvature[it] * path.curvature[it] }
    }

    /** The fastest line found from the driver's own and from the line of least bending. */
    fun best(): LineDrive {
        val own = fastest(base)
        val smooth = fastest(smoothest(base))
        return if (smooth.seconds < own.seconds - options.minGainSeconds) smooth else own
    }

    /**
     * The one bump on the driver's line worth the most, a whole number of steps high, or null when
     * none gains [LineSearchOptions.minGainSeconds]. Of bumps worth the same to within that, the
     * lowest wins, then the earliest, so two equal variants always give the same answer.
     */
    @Suppress("NestedBlockDepth") // Every place, height and side in turn.
    fun bestSingle(): SingleChange? {
        val steps = (options.singleMaxMeters / options.singleStepMeters).roundToInt()
        var best: SingleChange? = null
        for ((station, half) in places) for (k in 1..steps) for (sign in Signs) {
            val bump = LineBump(station, half, sign * k * options.singleStepMeters)
            val gain = gainOf(bump, whole = true) ?: continue
            val known = best
            val better = known == null || gain > known.gainSeconds + options.minGainSeconds ||
                (gain > known.gainSeconds - options.minGainSeconds && smaller(bump, known.bump))
            if (gain >= options.minGainSeconds && better) {
                val half1 = gainOf(bump.copy(meters = bump.meters / 2), whole = true) ?: 0.0
                val over = gainOf(bump.copy(meters = bump.meters * OverShare), whole = false) ?: 0.0
                best = SingleChange(bump, baseDrive.seconds - gain, gain, half1, over, coarseGain(bump))
            }
        }
        return best
    }

    /** [bump] alone on the driver's line: the time it gains; null when it does not fit ([whole]: at full height). */
    fun gainOf(bump: LineBump, whole: Boolean): Double? {
        val line = moved(base, bump)?.takeIf {
            !whole || abs(it[bump.station] - base[bump.station] - bump.meters) < RoomSlackMeters
        }
        return line?.let { baseDrive.seconds - drive(it).seconds }?.takeIf { it.isFinite() }
    }

    /** What [bump] gains with every line averaged over twice the car's length; the base time lost when undrivable. */
    private fun coarseGain(bump: LineBump): Double {
        fun seconds(offsets: DoubleArray) = profile(path(offsets, 2 * carStations), entryMps).let {
            if (it.feasible) it.seconds else Double.POSITIVE_INFINITY
        }
        val gain = moved(base, bump)?.let { seconds(base) - seconds(it) }
        return gain?.takeIf { it.isFinite() } ?: -baseDrive.seconds
    }

    private fun smaller(a: LineBump, b: LineBump): Boolean =
        abs(a.meters) < abs(b.meters) || (abs(a.meters) == abs(b.meters) && a.station < b.station)

    private companion object {
        val Signs = listOf(1.0, -1.0)

        /** A bump the road leaves less than a tenth of is no change. */
        const val MinBumpShare = 0.1

        /** Offsets within a millimetre of the room are in it. */
        const val RoomSlackMeters = 1e-3

        /** A variant's side force may change a quarter faster than the driver's own line does: that he can learn. */
        const val JerkSlack = 1.25

        /** The time a car takes to answer the steering wheel, about. */
        const val JerkSeconds = 0.4

        /** Overdone by half. */
        const val OverShare = 1.5
    }
}

/** [this] car using only [share] of each of its limits: a driver who drives that far below them. */
fun CarLimits.scaled(share: Double): CarLimits = CarLimits { speed ->
    val at = this.at(speed)
    // A drive limit below zero is drag, which stays whoever drives.
    val drive = if (at.drive > 0) at.drive * share else at.drive
    AxisLimits(at.brake * share, drive, at.left * share, at.right * share, at.blend)
}

/**
 * [values] averaged over [window] stations either side; towards an end over what there is on both
 * sides, so the ends stay where they are.
 */
internal fun averaged(values: DoubleArray, window: Int): DoubleArray = DoubleArray(values.size) { i ->
    val reach = min(window, min(i, values.size - 1 - i))
    var sum = 0.0
    for (j in i - reach..i + reach) sum += values[j]
    sum / (2 * reach + 1)
}
