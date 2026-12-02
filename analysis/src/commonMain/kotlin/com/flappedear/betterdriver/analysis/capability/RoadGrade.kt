package com.flappedear.betterdriver.analysis.capability

import kotlin.math.abs
import kotlin.math.sqrt

// Gravity (FBBD-512). The envelope is what the tyres give along and across the road, so what
// gravity gives or takes on a slope must not be booked as braking or drive.
//
// Along the road: m·dv/dt = F − m·g·sin(grade), grade positive uphill, so the tyres' share is
// F/m = dv/dt + g·sin(grade). Braking up a 5 % hill at 1.00 g of tyre shows 1.05 g in the speed;
// the correction takes the 0.05 g off again, and adds it back for the drive that the hill hid.
// That holds for an acceleration worked out from the speed ([LongitudinalSource.Speed]). An
// accelerometer fixed to the car ([LongitudinalSource.Accelerometer]) measures the road's push on
// the car and not the fall, so along a sloping road it reads dv/dt + g·sin(grade) already: it is
// left as it is, and correcting it would count the hill twice. What it does hold is the body's own
// pitch and roll under braking and cornering, about 1 to 3° on a road car, which is not taken off.
//
// Across the road nothing can be measured: banking needs the road's cross slope, which neither a
// height nor an accelerometer in a rolling body gives. It stays in the lateral limits and is said
// as spread ([BankingSpreadG]).

/**
 * The road's grade is the slope of the heights over this far either side: a GNSS height wanders by
 * about half a metre from fix to fix, which over 80 m is 0.6 % of grade, 0.006 g, while a circuit's
 * crests and dips are longer than that.
 */
internal const val GradeHalfSpanMeters = 40.0

/** The height is used when it is there for at least this share of the moving samples, as the accelerometer is. */
internal const val AltitudeCoverage = 0.5

/**
 * A track's cross slope for drainage is 1.5 to 3 %, and a banked or off-camber corner is a few
 * per cent more: g·sin of 3 % is 0.03 g that the tyres did not give or did give unseen. Added to
 * the spread of every lateral limit, as banking cannot be measured.
 */
const val BankingSpreadG = 0.03

/**
 * A height this far from the fixes either side of it is a fault of the receiver or the file (a
 * 0 m written with the last row of a recording), not the road: at 60 m/s up a 20 % slope a car
 * climbs 1.2 m in a tenth of a second.
 */
internal const val MaxHeightStepMeters = 3.0

/**
 * No grade steeper than this is believed: the steepest a circuit has is 17 to 18 % (the
 * Nordschleife, Eau Rouge). More is a fault in the heights, and the sample then says nothing
 * along the road.
 */
internal const val MaxGradeSine = 0.25

/** Keeps a slope's sum of squares from dividing by nothing. */
private const val Tiny = 1e-9

/**
 * The sine of the road's grade at each of [samples] (positive uphill), from the height against
 * the distance driven, as a straight line fitted over [GradeHalfSpanMeters] either side; NaN where
 * the car has not moved that far without a break ([gapSeconds]: a longer wait between two samples
 * is a loss of signal). Null when the samples have no usable height.
 */
internal fun roadGrade(samples: CarSamples, gapSeconds: Double): DoubleArray? {
    val height = samples.altitudeMeters?.let(::withoutFaults) ?: return null
    val n = samples.size
    val grade = DoubleArray(n) { Double.NaN }
    fun good(i: Int) = height[i].isFinite() && samples.speedMps[i].isFinite()
    var from = 0
    while (from < n) {
        var to = from
        if (good(from)) {
            while (to + 1 < n && good(to + 1) && samples.timeSeconds[to + 1] - samples.timeSeconds[to] <= gapSeconds) {
                to++
            }
            gradeOfRun(samples, height, from, to, grade)
        }
        from = to + 1
    }
    val moving = (0 until n).count { samples.speedMps[it].isFinite() }
    return grade.takeIf { moving > 0 && grade.count { it.isFinite() } >= moving * AltitudeCoverage }
}

/** [heights] with NaN for every one that stands [MaxHeightStepMeters] apart from the fixes either side of it. */
private fun withoutFaults(heights: DoubleArray): DoubleArray = DoubleArray(heights.size) { i ->
    val near = listOfNotNull(heights.getOrNull(i - 1), heights.getOrNull(i + 1)).filter { it.isFinite() }
    if (near.isNotEmpty() && near.all { abs(it - heights[i]) > MaxHeightStepMeters }) Double.NaN else heights[i]
}

/** Fills [grade] for the unbroken run of [samples] from index [from] to [to], with their [heights]. */
private fun gradeOfRun(samples: CarSamples, heights: DoubleArray, from: Int, to: Int, grade: DoubleArray) {
    val count = to - from + 1
    // Distance from the run's first sample, and running sums for the fitted line.
    val x = DoubleArray(count)
    for (k in 1 until count) {
        val i = from + k
        val seconds = samples.timeSeconds[i] - samples.timeSeconds[i - 1]
        x[k] = x[k - 1] + (samples.speedMps[i] + samples.speedMps[i - 1]) / 2 * seconds
    }
    val sums = LineSums(x, DoubleArray(count) { heights[from + it] })
    var lo = 0
    var hi = 0
    for (k in 0 until count) {
        while (x[k] - x[lo] > GradeHalfSpanMeters) lo++
        while (hi + 1 < count && x[hi + 1] - x[k] <= GradeHalfSpanMeters) hi++
        if (x[hi] - x[lo] >= GradeHalfSpanMeters) {
            val slope = sums.slope(lo, hi)
            val sine = slope / sqrt(1 + slope * slope)
            if (abs(sine) <= MaxGradeSine) grade[from + k] = sine
        }
    }
}

/** Running sums of [x] and [y] for the least-squares line through any stretch of them. */
private class LineSums(x: DoubleArray, y: DoubleArray) {
    private val sx = DoubleArray(x.size + 1)
    private val sy = DoubleArray(x.size + 1)
    private val sxx = DoubleArray(x.size + 1)
    private val sxy = DoubleArray(x.size + 1)

    init {
        for (i in x.indices) {
            sx[i + 1] = sx[i] + x[i]
            sy[i + 1] = sy[i] + y[i]
            sxx[i + 1] = sxx[i] + x[i] * x[i]
            sxy[i + 1] = sxy[i] + x[i] * y[i]
        }
    }

    /** The slope of the line through points [lo] to [hi]; NaN when they share one x. */
    fun slope(lo: Int, hi: Int): Double {
        val n = hi - lo + 1
        val x = sx[hi + 1] - sx[lo]
        val y = sy[hi + 1] - sy[lo]
        val spread = n * (sxx[hi + 1] - sxx[lo]) - x * x
        return if (abs(spread) < Tiny) Double.NaN else (n * (sxy[hi + 1] - sxy[lo]) - x * y) / spread
    }
}

/** The acceleration the tyres give along the road, in g, and whether gravity is out of it. */
internal class TyreLongitudinal(val g: DoubleArray, val gradeCorrected: Boolean)

/**
 * [samples]' acceleration along the car as the tyres give it: the speed's own plus the sine of the
 * grade where there is a height (NaN where the grade is not known, so a sample is never half
 * corrected), an accelerometer's as it is. Without a height nothing is corrected and it says so.
 */
internal fun tyreLongitudinal(samples: CarSamples, gapSeconds: Double): TyreLongitudinal {
    if (samples.longitudinalSource == LongitudinalSource.Accelerometer) {
        return TyreLongitudinal(samples.longitudinalG, gradeCorrected = true)
    }
    val grade = roadGrade(samples, gapSeconds)
    return if (grade == null) {
        TyreLongitudinal(samples.longitudinalG, gradeCorrected = false)
    } else {
        TyreLongitudinal(DoubleArray(samples.size) { samples.longitudinalG[it] + grade[it] }, gradeCorrected = true)
    }
}
