package com.flappedear.betterdriver.timing.steering

import com.flappedear.betterdriver.recorder.Provenance
import com.flappedear.betterdriver.recorder.SessionInfo
import kotlinx.serialization.Serializable

/** How the steering geometry was established. Wheel travel alone cannot establish it. */
@Serializable
enum class SteeringSource { FrsSpecification, VerifiedProfile, Unverified }

/**
 * Immutable geometry for one vehicle configuration. [profile] is an opaque key for comparisons,
 * never a VIN. A caller supplying a verified calibration must change the key when the car changes.
 */
@Serializable
data class SteeringModel(
    val profile: String,
    val ratio: Double,
    val wheelbaseMeters: Double,
    val source: SteeringSource,
) {
    val reliable: Boolean
        get() = when (source) {
            SteeringSource.FrsSpecification -> this == Frs
            SteeringSource.VerifiedProfile ->
                Profile.matches(profile) && ratio.positiveFinite() && wheelbaseMeters.positiveFinite()
            SteeringSource.Unverified -> false
        }

    /** A single optional token in coach events. Keep the existing comma-separated pass format. */
    fun token(): String? = if (reliable) "${source.name}:$profile:$ratio:$wheelbaseMeters" else null

    companion object {
        val Frs = SteeringModel("scion_frs_2013", FrsSteeringRatio, FrsWheelbaseMeters, SteeringSource.FrsSpecification)

        private val Profile = Regex("[A-Za-z0-9._-]{1,80}")
        private const val Fields = 4

        /** Missing, malformed and future tokens leave the other measurements readable. */
        fun fromToken(token: String?): SteeringModel? {
            val parts = token?.split(':')?.takeIf { it.size == Fields } ?: return null
            val fields = parts.iterator()
            val source = fields.next()
            val id = fields.next()
            val origin = SteeringSource.entries.firstOrNull { it.name == source }
            val r = fields.next().toDoubleOrNull()
            val b = fields.next().toDoubleOrNull()
            return if (origin != null && r != null && b != null) {
                SteeringModel(id, r, b, origin).takeIf { it.reliable }
            } else {
                null
            }
        }
    }
}

private fun Double.positiveFinite() = isFinite() && this > 0.0

private val SimulatedReceivers = setOf(Provenance.DemoDevice, "Demo track", "Simulated GPS")

private val FrsName = Regex(
    """(?:201[3-6] (?:Scion )?FR-?S|(?:Scion )?FR-?S(?: 201[3-6])?)""",
    RegexOption.IGNORE_CASE,
)

/**
 * The car selected for this recording is frozen in SessionInfo at START on both platforms.
 * Never infer geometry from a channel name, an imported title, or another session's reference.
 */
fun steeringModelFor(info: SessionInfo): SteeringModel? {
    val recorded = info.imported == null && info.devices.none { it in SimulatedReceivers } &&
        info.channels.none { it.provenance == Provenance.SIMULATED }
    return SteeringModel.Frs.takeIf { recorded && FrsName.matches(info.car.trim()) }
}

/** A push comparison requires the same supported geometry, including the vehicle identity. */
fun SteeringPass.pushDifference(other: SteeringPass): Double? {
    val a = pushDeg
    val b = other.pushDeg
    val compatible = model?.reliable == true && model == other.model
    return if (compatible && a != null && b != null) (a - b).takeIf { it.isFinite() } else null
}
