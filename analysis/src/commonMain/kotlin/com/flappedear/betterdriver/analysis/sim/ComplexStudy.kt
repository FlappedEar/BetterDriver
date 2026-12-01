package com.flappedear.betterdriver.analysis.sim

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How a complex is studied (FBBD-513). [marginMeters]: kept between the car's middle and the
 * track's edge: half the car, the map's and the receiver's error, the spread of the driver's
 * placing. [smoothMeters]: a driven line's positions are averaged over this length before its bends are
 * read, since a receiver's noise from station to station would read as bends nobody drove. [minPasses]:
 * fewer clean passes than this say too little about the driver. [minChangeSeconds]: a change that
 * cannot be counted on for this much is not worth a driver's attention.
 */
class StudyOptions(
    val marginMeters: Double = 1.5,
    val smoothMeters: Double = 8.0,
    val minPasses: Int = 3,
    val minChangeSeconds: Double = 0.05,
    val search: LineSearchOptions = LineSearchOptions(),
)

/**
 * How far the model's time for a pass it has not seen is from the measured one (FBBD-513), over
 * [passes] passes each left out in turn: [biasSeconds] the usual error (median, model minus
 * measured) and [spreadSeconds] its robust spread. Advice must beat this.
 */
class ModelError(val biasSeconds: Double, val spreadSeconds: Double, val passes: Int) {
    /**
     * How far the middle of that many passes is expected to be from the model: a change is proved
     * on the middle of the passes after it against the middle of those before, so one pass's
     * spread, which is mostly the driver's own from lap to lap, counts by the root of their number.
     */
    val standardSeconds: Double get() = spreadSeconds / sqrt(passes.toDouble())
}

/**
 * One complex of linked corners compared three ways (FBBD-513), all from the same place, speed,
 * heading and lateral position and timed to the same horizon:
 *
 * - A, [actualSeconds]: a real clean pass of the driver, the one of typical (median) time.
 * - B, [pace]: the same line with the best speed profile the car's demonstrated limits allow.
 * - C, [line]: the fastest changed line found, with its own speed profile.
 *
 * A to B is the pace hypothesis ([paceGainSeconds]): time in how the line is driven. B to C is the
 * geometry hypothesis ([geometryGainSeconds]): time in where the line goes. [driverShare] is the
 * share of the car's limits at which the model drives the driver's line in the driver's time; 1
 * when he is at or beyond them. [change] is the one change to his line worth the most, simulated on
 * its own at the demonstrated limits, and [changeAtDriverPaceSeconds] what that same change gains
 * at the driver's own share of them. [error] is the model's error on passes it has not seen; null
 * with too few to tell.
 */
@Suppress("LongParameterList") // Each is one finding of the study.
class ComplexStudy(
    val span: SearchSpan,
    val passes: Int,
    val baseOffsets: DoubleArray,
    val entryMps: Double,
    val actualSeconds: Double,
    val pace: LineDrive,
    val line: LineDrive,
    val driverShare: Double,
    val change: SingleChange?,
    val changeAtDriverPaceSeconds: Double?,
    val error: ModelError?,
    private val minChangeSeconds: Double,
) {
    val paceGainSeconds: Double get() = actualSeconds - pace.seconds

    /**
     * The one change worth asking of the driver, or null: it pays done in full, by half and
     * overdone, and what it can be counted on for after the model's error is at least
     * [StudyOptions.minChangeSeconds].
     */
    val advised: SingleChange?
        get() = change?.takeIf { it.robust && (cautiousChangeSeconds ?: 0.0) >= minChangeSeconds }

    val geometryGainSeconds: Double get() = pace.seconds - line.seconds

    /**
     * What the one change can be counted on for: the least of doing it in full and overdoing it at
     * the demonstrated limits and of doing it at the driver's own pace, less the model's usual
     * error and the spread of the middle of the passes. Null without a change or a measured error.
     */
    val cautiousChangeSeconds: Double?
        get() {
            val c = change ?: return null
            val e = error ?: return null
            val least = min(c.cautiousGainSeconds, changeAtDriverPaceSeconds ?: c.cautiousGainSeconds)
            return least - abs(e.biasSeconds) - e.standardSeconds
        }
}

/**
 * Studies the complex [span] of [corridor] (a stretch with two ends) from the driver's [passes]
 * through it and the car's [car] limits. Null with fewer than [StudyOptions.minPasses] passes.
 * The driver's line is the middle (median) of his passes at each station, smoothed: where every
 * pass shares a mistake, that mistake is the line, which is the point.
 */
fun studyComplex(
    corridor: Corridor,
    span: SearchSpan,
    passes: List<CorridorPass>,
    car: CarLimits,
    options: StudyOptions = StudyOptions(),
): ComplexStudy? {
    if (passes.size < options.minPasses) return null
    val stationMeters = corridor.centre.length / (corridor.size - 1)
    val window = max(1, (options.smoothMeters / stationMeters / 2).roundToInt())
    val base = corridor.smoothed(DoubleArray(corridor.size) { i -> median(passes.map { it.offsets[i] }) }, window)
    val typical = passes.sortedBy { it.seconds(span.from, span.horizon) }[(passes.size - 1) / 2]
    val actual = typical.seconds(span.from, span.horizon)
    val room = corridor.room(options.marginMeters).including(base)
    val entry = typical.speedsMps[span.from]
    val search = LineSearch(corridor, span, car, entry, room, base, options.search)
    val best = search.best()
    val share = driverShare(actual) { s ->
        LineSearch(corridor, span, car.scaled(s), entry, room, base, options.search).baseDrive.seconds
    }
    val change = search.bestSingle()
    val atPace = change?.let {
        LineSearch(corridor, span, car.scaled(share), entry, room, base, options.search)
            .gainOf(it.bump, whole = true)
    }
    val error = modelError(corridor, span, passes, car, window, options)
    return ComplexStudy(
        span, passes.size, base, search.entryMps, actual, search.baseDrive, best, share, change, atPace, error,
        options.minChangeSeconds,
    )
}

/**
 * The share of the car's limits at which [seconds] (the model's time on the driver's line at a
 * share) equals [actual], found by halving between [MinShare] and 1; 1 when the driver is as fast
 * as the limits or faster, [MinShare] when he is slower than that.
 */
internal fun driverShare(actual: Double, seconds: (Double) -> Double): Double {
    var low = MinShare
    var high = 1.0
    val settled = seconds(high) >= actual || seconds(low) <= actual
    if (settled) return if (seconds(high) >= actual) high else low
    repeat(ShareSteps) {
        val mid = (low + high) / 2
        if (seconds(mid) > actual) low = mid else high = mid
    }
    return (low + high) / 2
}

/**
 * The model's error on passes it has not seen: each pass in turn is left out, the driver's share of
 * the limits is taken from the others (the median of theirs, each on its own line from its own
 * entry speed), and the left-out pass's time on its own line is predicted with it. Null with fewer
 * than [StudyOptions.minPasses] passes.
 */
@Suppress("LongParameterList") // The study's own inputs, passed on.
private fun modelError(
    corridor: Corridor,
    span: SearchSpan,
    passes: List<CorridorPass>,
    car: CarLimits,
    window: Int,
    options: StudyOptions,
): ModelError? {
    if (passes.size < options.minPasses) return null
    val lines = passes.map { corridor.smoothed(it.offsets, window) }
    fun seconds(i: Int, share: Double): Double {
        val room = corridor.room(options.marginMeters).including(lines[i])
        val entry = passes[i].speedsMps[span.from]
        val search = LineSearch(corridor, span, car.scaled(share), entry, room, lines[i], options.search)
        return search.baseDrive.profile.seconds
    }
    val shares = passes.indices.map { i -> driverShare(passes[i].seconds(span.from, span.horizon)) { seconds(i, it) } }
    val errors = passes.indices.map { i ->
        val others = median(shares.filterIndexed { j, _ -> j != i })
        seconds(i, others) - passes[i].seconds(span.from, span.horizon)
    }
    val bias = median(errors)
    return ModelError(bias, MadToSigma * median(errors.map { abs(it - bias) }), passes.size)
}

/**
 * The line [offsets] with its positions averaged over [window] stations either side, twice, so no
 * step is left, and read back as offsets where it crosses each station. Positions are averaged,
 * not offsets: a centre line's own bends start and end abruptly, a driven line's offsets from it
 * carry the opposite of every such step, and averaging those would put bends into the line that
 * nobody drove. Towards an end the window shrinks to what there is on both sides, so the ends stay
 * where they are.
 */
internal fun Corridor.smoothed(offsets: DoubleArray, window: Int): DoubleArray {
    val line = line(offsets)
    val x = averaged(averaged(line.x, window), window)
    val y = averaged(averaged(line.y, window), window)
    // Read where the averaged line crosses each station's own normal: the averaged point has also
    // moved along the road, and on a line that runs across the road that is a move across it.
    val c = DoubleArray(offsets.size) { cos(centre.heading[it]) }
    val s = DoubleArray(offsets.size) { sin(centre.heading[it]) }
    fun along(i: Int, j: Int) = (x[j] - centre.x[i]) * c[i] + (y[j] - centre.y[i]) * s[i]
    fun across(i: Int, j: Int) = (y[j] - centre.y[i]) * c[i] - (x[j] - centre.x[i]) * s[i]
    return DoubleArray(offsets.size) { i ->
        val at = along(i, i)
        val other = (if (at > 0) i - 1 else i + 1).coerceIn(0, offsets.size - 1)
        val span = along(i, other) - at
        val here = across(i, i)
        if (other == i || span * at >= 0.0) here else here + (across(i, other) - here) * (-at / span)
    }
}

/** The middle value; the mean of the two middle ones of an even count. */
internal fun median(values: List<Double>): Double {
    require(values.isNotEmpty()) { "no median of nothing" }
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
}

/** A driver below three tenths of the car's limits is not driving a lap the model can read. */
internal const val MinShare = 0.3

/** Twenty halvings find the share to a millionth. */
private const val ShareSteps = 20

/** A median absolute deviation times this is a standard deviation, for errors spread as a bell curve. */
internal const val MadToSigma = 1.4826
