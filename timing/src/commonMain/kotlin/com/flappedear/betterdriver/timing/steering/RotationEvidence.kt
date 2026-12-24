package com.flappedear.betterdriver.timing.steering

import kotlin.math.PI
import kotlin.math.abs

private const val KmhPerMps = 3.6
private const val DegreesPerRad = 180.0 / PI
private const val FullCircle = 360.0
private const val HalfCircle = 180.0
private const val MinDps = 12.0
private const val MinSlipDeg = 4.0
private const val MinSpeed = 25.0
private const val MaxSkewUs = 80_000L
private const val CalibrationSamples = 4
private const val CalibrationTolerance = 0.30

internal fun SteerSample.direct(axis: MotionAxis, source: MotionSource): Double? =
    motion?.get(axis)?.takeIf { it.source == source && it.ageUs <= MaxSkewUs }?.value

private fun SteerSample.pathRate(): Double? {
    val speed = speedKmh?.takeIf { it.isFinite() && it >= MinSpeed }
    val bend = bendPerMeter?.takeIf { it.isFinite() }
    return if (speed != null && bend != null) speed / KmhPerMps * bend * DegreesPerRad else null
}

/**
 * A raw Z gyro has no declared left sign. Only use it after several ordinary samples of
 * the same turn agree in scale and polarity with the path. This is a consistency check,
 * not another vote for a slide. A conflicting, stale or tilted sensor stays untrusted.
 */
internal fun SteerSample.packetTime(axis: MotionAxis): Long? =
    motion?.get(axis)?.let { tMicros?.minus(it.ageUs) }

internal fun List<SteerSample>.gyroSign(start: Int, before: Int): Double? {
    val votes = (before - 1 downTo start).takeWhile { consecutive(this[it], this[it + 1]) }
        .distinctBy { this[it].packetTime(MotionAxis.DeviceZDps) }
    val signs = votes.mapNotNull { i ->
        val p = this[i]
        val path = p.pathRate() ?: return@mapNotNull null
        val z = p.direct(MotionAxis.DeviceZDps, MotionSource.Inertial) ?: return@mapNotNull null
        if (abs(path) >= MinDps && abs(abs(z / path) - 1) <= CalibrationTolerance) {
            if (path * z > 0) 1.0 else -1.0
        } else {
            null
        }
    }
    return signs.distinct().singleOrNull()?.takeIf { signs.size >= CalibrationSamples }
}

internal data class RotationEvidence(
    val excessDps: Double?,
    val slipDeg: Double?,
    val rateAxis: MotionAxis,
) {
    fun supports(axis: MotionAxis): Boolean = when (axis) {
        MotionAxis.BodyDeg -> (slipDeg ?: 0.0) >= MinSlipDeg
        else -> rateAxis == axis && (excessDps ?: 0.0) >= MinDps
    }
}

internal fun SteerSample.rotation(side: Double, sign: Double?): RotationEvidence {
    val body = direct(MotionAxis.BodyDeg, MotionSource.Inertial)
    val course = direct(MotionAxis.CourseDeg, MotionSource.Navigation)
    val path = pathRate()
    val rate = direct(MotionAxis.YawDps, MotionSource.Inertial)
    val z = direct(MotionAxis.DeviceZDps, MotionSource.Inertial)
    val yaw = rate ?: sign?.let { z?.times(it) }
    val slip = if (body != null && course != null && path != null) {
        ((body - course + HalfCircle).mod(FullCircle) - HalfCircle) * side
    } else {
        null
    }
    val excess = if (path != null && yaw != null && path * side > 0.0) (yaw - path) * side else null
    val axis = if (rate != null) MotionAxis.YawDps else MotionAxis.DeviceZDps
    return RotationEvidence(excess, slip, axis)
}

/** Rear minus front axle mean, for context only. No powered axle or tyre circumference is assumed. */
internal fun SteerSample.axleDifference(): Double? {
    val speeds = listOf(
        MotionAxis.FrontLeftKmh, MotionAxis.FrontRightKmh, MotionAxis.RearLeftKmh, MotionAxis.RearRightKmh,
    ).map { direct(it, MotionSource.WheelSpeeds) ?: return null }
    val (fl, fr) = speeds
    return (speeds.takeLast(2).sum() - fl - fr) / 2
}
