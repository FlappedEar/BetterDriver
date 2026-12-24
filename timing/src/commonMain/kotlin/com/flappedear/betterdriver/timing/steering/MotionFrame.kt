package com.flappedear.betterdriver.timing.steering

import com.flappedear.betterdriver.recorder.Provenance
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Normalised inputs on the position clock. Positive angles, rates and lateral g point left. */
@Serializable
enum class MotionAxis {
    WheelDeg, ThrottlePct, BrakePct, BrakeBar, Rpm, Gear, ForwardG, LeftG, YawDps, BodyDeg, CourseDeg,
    FrontLeftKmh, FrontRightKmh, RearLeftKmh, RearRightKmh, DeviceZDps,
}

/** A derived signal may carry context, but cannot independently corroborate a movement. */
@Serializable
enum class MotionSource { Wheel, Pedals, Transmission, Inertial, Navigation, WheelSpeeds, Derived }

@Serializable
data class MotionReading(val value: Double, val ageUs: Long, val source: MotionSource)

private const val MaxAgeUs = 150_000L
private const val MaxPct = 100.0
private const val Gravity = 9.80665

/** Ages survive a change from the session to the lap clock. Missing values are never filled with zero. */
@Serializable
data class MotionFrame(
    val readings: Map<MotionAxis, MotionReading>,
    /** The receiver delay already used to align these readings. Zero on a corrected recording. */
    val fixAgeUs: Long = 0L,
) {
    operator fun get(axis: MotionAxis): MotionReading? = readings[axis]?.takeIf {
        it.value.isFinite() && it.ageUs in 0..MaxAgeUs
    }

    fun packet(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun read(packet: String?): MotionFrame? = packet?.let {
            runCatching { Json.decodeFromString(serializer(), it) }.getOrNull()
        }
    }
}

/** A binding is shared by the recorder reader and the post-session channel sampler. */
class MotionBinding(
    val axis: MotionAxis,
    private val source: MotionSource,
    private val scale: Double = 1.0,
) {
    fun reading(raw: Double, ageUs: Long): MotionReading? {
        val value = raw * scale
        val valid = when (axis) {
            MotionAxis.ThrottlePct, MotionAxis.BrakePct -> value in 0.0..MaxPct
            MotionAxis.BrakeBar, MotionAxis.Rpm, MotionAxis.FrontLeftKmh, MotionAxis.FrontRightKmh,
            MotionAxis.RearLeftKmh, MotionAxis.RearRightKmh -> value >= 0.0
            MotionAxis.Gear -> value >= 1.0 && value % 1.0 == 0.0
            else -> true
        }
        return if (valid && value.isFinite() && ageUs in 0..MaxAgeUs) MotionReading(value, ageUs, source) else null
    }
}

private val WheelSpeeds = mapOf(
    "wheel_speed_fl" to MotionAxis.FrontLeftKmh, "wheel_speed_fr" to MotionAxis.FrontRightKmh,
    "wheel_speed_rl" to MotionAxis.RearLeftKmh, "wheel_speed_rr" to MotionAxis.RearRightKmh,
)

private fun gravityScale(unit: String): Double? = when (unit) {
    "g" -> 1.0
    "m/s2", "m/s²" -> 1.0 / Gravity
    else -> null
}

private val IndependentMotion = setOf<Provenance?>(
    Provenance.MEASURED_ACCELEROMETER, Provenance.MEASURED_CAN, Provenance.MEASURED_OBD,
)
private val Navigation = setOf<Provenance?>(Provenance.MEASURED_GPS, Provenance.MEASURED_GNSS_RECEIVER)

private fun inertialBinding(name: String, unit: String, provenance: Provenance?): MotionBinding? {
    val source = if (provenance in IndependentMotion) MotionSource.Inertial else MotionSource.Derived
    val scale = gravityScale(unit)
    return when (name) {
        "yaw_rate_left" -> MotionBinding(MotionAxis.YawDps, source).takeIf { unit == "deg/s" }
        "gyro_z" -> MotionBinding(MotionAxis.DeviceZDps, source).takeIf { unit == "deg/s" }
        "body_heading_left" -> MotionBinding(MotionAxis.BodyDeg, source).takeIf { unit == "deg" }
        "course_left" ->
            MotionBinding(MotionAxis.CourseDeg, MotionSource.Navigation).takeIf {
                unit == "deg" && provenance in Navigation
            }
        "accel_forward" -> scale?.let { MotionBinding(MotionAxis.ForwardG, source, it) }
        "accel_left" -> scale?.let { MotionBinding(MotionAxis.LeftG, source, it) }
        else -> null
    }
}

private val Pedals = mapOf(
    "throttle" to MotionAxis.ThrottlePct, "accelerator" to MotionAxis.ThrottlePct,
    "pedal_d" to MotionAxis.ThrottlePct, "pedal_e" to MotionAxis.ThrottlePct,
    "brake" to MotionAxis.BrakePct, "brake_position" to MotionAxis.BrakePct, "brake_pos" to MotionAxis.BrakePct,
    "accelerator_pos" to MotionAxis.ThrottlePct, "accelerator_pedal" to MotionAxis.ThrottlePct,
    "throttle_pos" to MotionAxis.ThrottlePct, "throttle_position" to MotionAxis.ThrottlePct,
)

fun wheelInDegrees(units: String): Boolean = units.trim().lowercase() in setOf("deg", "°")

/** Only documented signs and units. VBD yaw plus a reconstructed VBO heading is not a sideslip sensor. */
@Suppress("CyclomaticComplexMethod")
fun motionBinding(channel: String, units: String, provenance: Provenance?): MotionBinding? {
    val key = channel.lowercase().removePrefix("obd_").removeSuffix("-obd").removeSuffix("-canbus")
    val unit = units.lowercase().trim()
    val measured = provenance?.measured == true
    val direct = measured || provenance == Provenance.SIMULATED
    val transmission = if (direct) MotionSource.Transmission else MotionSource.Derived
    val pedal = if (direct) MotionSource.Pedals else MotionSource.Derived
    return when {
        key in setOf("steering_angle", "steering_wheel_angle") && wheelInDegrees(unit) ->
            MotionBinding(MotionAxis.WheelDeg, if (direct) MotionSource.Wheel else MotionSource.Derived)
        key in Pedals && unit == "%" -> MotionBinding(Pedals.getValue(key), pedal)
        key in Pedals && unit == "fraction" -> MotionBinding(Pedals.getValue(key), pedal, MaxPct)
        key == "brake_pressure" && unit == "bar" -> MotionBinding(MotionAxis.BrakeBar, pedal)
        key in setOf("rpm", "engine_rpm") && unit == "rpm" -> MotionBinding(MotionAxis.Rpm, transmission)
        key == "gear" && unit in setOf("", "gear") -> MotionBinding(MotionAxis.Gear, transmission)
        key in WheelSpeeds && unit == "km/h" && measured ->
            MotionBinding(WheelSpeeds.getValue(key), MotionSource.WheelSpeeds)
        else -> inertialBinding(key, unit, provenance)
    }
}
