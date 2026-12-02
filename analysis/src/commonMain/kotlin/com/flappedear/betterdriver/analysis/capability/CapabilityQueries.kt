package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.sim.GgvBand
import com.flappedear.betterdriver.analysis.sim.GgvEnvelope
import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import com.flappedear.betterdriver.analysis.sim.MpsPerKmh
import kotlin.math.abs

// What the coach asks of an envelope (FBBD-512). The speed profile reads limits in a straight line
// between bands (GgvEnvelope.at); advice asks a plainer question, whether the driver has shown a
// limit at a speed, and gets the answer of the band that speed lies nearest to, with its basis.

/** The band of this envelope nearest to [speedMps] (the slower of two as near). */
fun GgvEnvelope.nearestBand(speedMps: Double): GgvBand = bands.minBy { abs(it.speedKmh - speedMps / MpsPerKmh) }

/** The limit of [axis] around [speedMps], with its basis, manoeuvres and spread. */
fun GgvEnvelope.limit(speedMps: Double, axis: Axis): GgvLimit = nearestBand(speedMps).limit(axis)

/**
 * What the driver has demonstrated of [axis] around [speedMps], in g: the limit there when it was
 * reached in separate manoeuvres at that speed, else null. An assumed limit is not his, and advice
 * that says "you have done this" must not lean on it.
 */
fun demonstrated(envelope: GgvEnvelope, speedMps: Double, axis: Axis): Double? =
    envelope.limit(speedMps, axis).takeIf { it.basis == LimitBasis.Demonstrated }?.g

/**
 * The highest limit of [axis] the driver has demonstrated at any speed, or null without one. A
 * band whose own limit lies far under it (braking at 0.25 g at walking pace on a track where 0.65 g
 * was shown) is a speed at which the car was never asked, not one at which it can do less.
 */
fun GgvEnvelope.highest(axis: Axis): GgvLimit? =
    bands.map { it.limit(axis) }.filter { it.basis == LimitBasis.Demonstrated }.maxByOrNull { it.g }

/** Whether every limit of [axis] in this envelope has a value to plan with (none is unknown). */
fun GgvEnvelope.knownFor(axis: Axis): Boolean = bands.none { it.limit(axis).basis == LimitBasis.Unknown }
