package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.corners.PedalScale
import com.flappedear.betterdriver.analysis.corners.brakingSourceQuality
import com.flappedear.betterdriver.analysis.corners.throttleScale
import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.data.accelerationAliasInG
import com.flappedear.betterdriver.analysis.data.declaredChannelUnit
import com.flappedear.betterdriver.analysis.data.effectiveChannelUnit
import com.flappedear.betterdriver.analysis.data.metresPerSecondPerSpeedUnit
import com.flappedear.betterdriver.analysis.driving.DrivingStateThresholds
import com.flappedear.betterdriver.analysis.map.AccelerometerSmoothingSeconds
import com.flappedear.betterdriver.analysis.map.GgStepSeconds
import com.flappedear.betterdriver.analysis.map.MinimumAccelerometerCoverage
import com.flappedear.betterdriver.analysis.map.TimedG
import com.flappedear.betterdriver.analysis.map.sessionGpsG
import com.flappedear.betterdriver.analysis.map.smoothedAt
import com.flappedear.betterdriver.analysis.sim.MpsPerKmh
import com.flappedear.betterdriver.analysis.vehicle.BrakeStopBar
import com.flappedear.betterdriver.analysis.vehicle.VehicleChannel
import com.flappedear.betterdriver.analysis.vehicle.vehicleChannel
import com.flappedear.betterdriver.recorder.GnssChannels

// A recorded session as samples on one clock (FBBD-512). Nothing is worked out anew here. The clock
// is the GNSS's, and the accelerations are the ones the G-G diagram shows (sessionGg): the
// accelerometer's two axes as telemetrySessionOf turned them to the car and levelled them against
// GPS (fitMount, fuseDirection: the mount correction), smoothed as there, else what GPS speed and
// heading give (gpsG). The car's own channels come at their own, slower rates and are read at the
// GNSS times by TelemetryChannel.valueAt, which never bridges a loss of signal: where a pedal has
// no value the sample has none, and counts for nothing that needs the pedal.

/** The samples are taken no faster than this, 25 Hz, the fastest receiver the app records. */
private const val FastestStepSeconds = 0.04

private const val Percent = 100.0

/**
 * [session] as the samples a capability model is estimated from, or null when it has no positions
 * to derive a movement from. One sample per GNSS fix (at the receiver's own rate, between 10 and
 * 25 Hz) where [sessionGpsG] has an acceleration: the car moving, away from the ends of a run of
 * fixes. The height is the receiver's ([GnssChannels.ALT_M]); the brake is the pedal the session's
 * checks trust ([brakingSourceQuality], pressed as the driving states read it) or else the brake
 * line pressure from [BrakeStopBar]; the throttle is the accelerator's share.
 */
fun carSamplesOf(session: TelemetrySession): CarSamples? {
    val rate = session.channel(Aliases.LATITUDE)?.baseIntervalSeconds ?: 0.0
    val step = if (rate > 0.0) rate.coerceIn(FastestStepSeconds, GgStepSeconds) else GgStepSeconds
    val gps = sessionGpsG(session, step)?.takeIf { it.isNotEmpty() } ?: return null
    val times = DoubleArray(gps.size) { gps[it].time }
    fun read(reader: ((Double) -> Double?)?) =
        reader?.let { r -> DoubleArray(times.size) { r(times[it]) ?: Double.NaN } }
    val measured = accelerometer(session, times)
    val speed = session.channel(Aliases.SPEED)
    val toMps = speed?.let { metresPerSecondPerSpeedUnit(effectiveChannelUnit(session, it.name)) } ?: MpsPerKmh
    val height = session.channels[GnssChannels.ALT_M.name]
    return CarSamples(
        timeSeconds = times,
        speedMps = DoubleArray(times.size) { speed?.valueAt(times[it])?.times(toMps) ?: Double.NaN },
        longitudinalG = DoubleArray(times.size) { (measured ?: gps)[it].longitudinalG },
        lateralG = DoubleArray(times.size) { (measured ?: gps)[it].lateralG },
        altitudeMeters = read(height?.let { c -> { t: Double -> c.valueAt(t) } }),
        brake = read(brakeReader(session)),
        throttle = read(throttleReader(session)),
        longitudinalSource = if (measured != null) LongitudinalSource.Accelerometer else LongitudinalSource.Speed,
    )
}

/**
 * The accelerometer's readings at [times] as [sessionGg][com.flappedear.betterdriver.analysis.map.sessionGg]
 * takes them (NaN where it has none), or null when the session lacks an axis in g or they cover
 * less than [MinimumAccelerometerCoverage] of [times], and GPS is used.
 */
private fun accelerometer(session: TelemetrySession, times: DoubleArray): List<TimedG>? {
    val longitudinal = accelerationAliasInG(session, Aliases.LONGITUDINAL_ACCELERATION)?.takeIf { it.supported }
    val lateral = accelerationAliasInG(session, Aliases.LATERAL_ACCELERATION)?.takeIf { it.supported }
    val readings = if (longitudinal == null || lateral == null) {
        emptyList()
    } else {
        times.map { t ->
            val x = smoothedAt(longitudinal.channel, t, AccelerometerSmoothingSeconds)
            val y = smoothedAt(lateral.channel, t, AccelerometerSmoothingSeconds)
            if (x == null || y == null) TimedG(t, Double.NaN, Double.NaN) else TimedG(t, y, x)
        }
    }
    val covered = readings.count { it.longitudinalG.isFinite() }
    return readings.takeIf { covered > 0 && covered >= times.size * MinimumAccelerometerCoverage }
}

/**
 * Whether the brake is applied at a time (1 or 0; null where the signal has no value): the pedal
 * when the session's checks trust it and it is in per cent or a share, as the driving states read
 * it; else the brake line pressure, applied from [BrakeStopBar], below which the foot only rests
 * on the pedal. Null when the car tells neither.
 */
private fun brakeReader(session: TelemetrySession): ((Double) -> Double?)? {
    val quality = brakingSourceQuality(session)
    val unit = declaredChannelUnit(session, quality.brakeName).trim()
    val pedal = session.channels[quality.brakeName]
        ?.takeIf { quality.brakeUsable && (unit.isEmpty() || unit == "%") }
    val on = DrivingStateThresholds().brakeOnPercent / if (quality.brakeScale == PedalScale.Fraction) Percent else 1.0
    val pressure = vehicleChannel(session, VehicleChannel.BrakePressure)
    return when {
        pedal != null -> applied(pedal, on)
        pressure != null -> applied(pressure, BrakeStopBar)
        else -> null
    }
}

private fun applied(channel: TelemetryChannel, on: Double): (Double) -> Double? =
    { t -> channel.valueAt(t)?.let { if (it >= on) 1.0 else 0.0 } }

/** The accelerator's share (0 to 1) at a time, null where it has no value; null when the session has none to read. */
private fun throttleReader(session: TelemetrySession): ((Double) -> Double?)? {
    val name = session.aliases[Aliases.THROTTLE].orEmpty()
    val channel = session.channels[name] ?: return null
    val unit = declaredChannelUnit(session, name).trim()
    val scale = throttleScale(session)
    val readable = scale != PedalScale.Unknown && (unit.isEmpty() || unit == "%")
    val perShare = if (scale == PedalScale.Fraction) 1.0 else Percent
    val share: (Double) -> Double? = { t -> channel.valueAt(t)?.let { it / perShare } }
    return share.takeIf { readable }
}
