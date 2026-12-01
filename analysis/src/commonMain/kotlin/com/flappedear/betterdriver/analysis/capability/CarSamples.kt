package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.data.TelemetryChannel

/** Where the acceleration along the car comes from, which decides what gravity does to it ([roadGrade]). */
enum class LongitudinalSource {
    /** The change of the GNSS speed: on a slope it holds gravity, which the tyres did not give. */
    Speed,

    /** An accelerometer fixed to the car: it feels the road's push only, so a slope is already left out. */
    Accelerometer,
}

/**
 * What the car did, on one clock (FBBD-512): the input of [estimateCapability]. Every array has one
 * value per moment of [timeSeconds] (rising); NaN is no reading at that moment. [speedMps] over the
 * ground, [longitudinalG] along the car (positive speeding up) and [lateralG] across it (positive to
 * the left, as in a left turn), as [GgPoint][com.flappedear.betterdriver.analysis.map.GgPoint] has
 * them. [altitudeMeters] when the receiver gives a height. [brake] is 1 with the pedal applied and 0
 * off it, [throttle] the accelerator's share from 0 to 1; either is null when the car does not
 * tell, and then a drop in speed is slowing, not braking.
 */
@Suppress("LongParameterList") // One array per quantity recorded: they travel together or not at all.
class CarSamples(
    val timeSeconds: DoubleArray,
    val speedMps: DoubleArray,
    val longitudinalG: DoubleArray,
    val lateralG: DoubleArray,
    val altitudeMeters: DoubleArray? = null,
    val brake: DoubleArray? = null,
    val throttle: DoubleArray? = null,
    val longitudinalSource: LongitudinalSource = LongitudinalSource.Speed,
) {
    init {
        val arrays = listOfNotNull(speedMps, longitudinalG, lateralG, altitudeMeters, brake, throttle)
        require(arrays.all { it.size == timeSeconds.size }) { "every quantity has one value per time" }
        require((1 until size).all { timeSeconds[it] > timeSeconds[it - 1] }) { "times rise" }
    }

    val size: Int get() = timeSeconds.size

    /** The usual time between two samples (the median), seconds; 0 with fewer than two. */
    val stepSeconds: Double = TelemetryChannel.medianInterval(timeSeconds)

    /** Whether the pedal is known at all: with it, only braking with the pedal applied sets the brake limit. */
    val hasBrake: Boolean get() = brake?.any { it.isFinite() } == true

    /** Whether the accelerator is known at all: with it, only full throttle sets the drive limit. */
    val hasThrottle: Boolean get() = throttle?.any { it.isFinite() } == true
}
