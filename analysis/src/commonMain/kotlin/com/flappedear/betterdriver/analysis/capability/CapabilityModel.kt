package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.sim.GgvEnvelope
import com.flappedear.betterdriver.io.Crc32
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The way the envelope is estimated; a model made another way is not merged with this one. */
const val CapabilityAlgorithm = "capability-manoeuvres-v1"

/** A recording a capability model was built from: its session, when it began, how long and how many laps. */
@Serializable
data class CapabilitySource(
    val sessionId: String,
    val startUtcMillis: Long,
    val seconds: Double = 0.0,
    /** The timed laps in it; null when the recording was not cut into laps. */
    val laps: Int? = null,
    /** The samples that counted: moving, with a signal, away from any gap. */
    val samples: Int = 0,
)

/** Separate manoeuvres of each axis, whatever speed bands they passed through. */
@Serializable
data class AxisCounts(val brake: Int = 0, val drive: Int = 0, val left: Int = 0, val right: Int = 0) {
    fun of(axis: Axis): Int = when (axis) {
        Axis.Brake -> brake
        Axis.Drive -> drive
        Axis.Left -> left
        Axis.Right -> right
    }

    operator fun plus(other: AxisCounts): AxisCounts =
        AxisCounts(brake + other.brake, drive + other.drive, left + other.left, right + other.right)
}

/**
 * What this car with this driver can do in [conditions] (FBBD-512): the G-G-V [envelope] the
 * model line is simulated with (FBBD-509), and how far to trust it.
 *
 * [pools] and [blendPool] are the manoeuvres it was worked out from, kept so that another session
 * adds to them ([merged]). [sources] are the sessions, [manoeuvres] their separate manoeuvres.
 * [gradeCorrected]: gravity along the road is out of the braking and drive limits, taken off with
 * the height or never in them (an accelerometer); false when the limits hold the track's slopes.
 * [brakeConfirmed]: the brake limit comes from braking with the pedal seen applied; false when
 * it is only the speed seen to drop, which engine braking and a hill do too. [driveConfirmed]: the
 * same for the drive and full throttle. [blendDemonstrated]: the envelope's blend was seen in
 * manoeuvres; false when it is [UndemonstratedBlend] for want of any. [evidence]: whether each
 * axis's limit is a ceiling the driver kept returning to or only the most asked so far
 * ([LimitEvidence]). [modelVersion] names the envelope's content: it changes when a limit does
 * and only then, so advice can say which envelope it was worked out with.
 */
@Serializable
data class CapabilityModel(
    val conditions: Conditions,
    val envelope: GgvEnvelope,
    val pools: List<BandPool> = emptyList(),
    val blendPool: AxisPool = AxisPool(),
    val sources: List<CapabilitySource> = emptyList(),
    val manoeuvres: AxisCounts = AxisCounts(),
    val gradeCorrected: Boolean = false,
    val brakeConfirmed: Boolean = false,
    val driveConfirmed: Boolean = false,
    val blendDemonstrated: Boolean = false,
    val evidence: AxisEvidence = AxisEvidence(),
    val modelVersion: String = envelopeVersion(envelope),
    val algorithm: String = CapabilityAlgorithm,
    val format: String = Format,
    val version: Int = Version,
) {
    /** The samples that counted, over all [sources]. */
    val samples: Int get() = sources.sumOf { it.samples }

    /** Whether the limit of [axis] is taken as the car's: a plateau, not the most asked so far. */
    fun atLimit(axis: Axis): Boolean = evidence.of(axis) == LimitEvidence.Plateau

    /**
     * This model and [other] of the same conditions as one: the manoeuvre pools together and the
     * envelope worked out again from them, so a limit two sessions each reached once is
     * demonstrated. A property holds for the whole only when it holds for both
     * ([gradeCorrected], [brakeConfirmed], [driveConfirmed]). A session counts once: when [other]
     * holds one this model already has, nothing is added. The newer conditions are kept.
     */
    fun merged(other: CapabilityModel): CapabilityModel {
        require(conditions.key == other.conditions.key) { "models of ${conditions.key} and ${other.conditions.key}" }
        val known = sources.map { it.sessionId }.toSet()
        return when {
            other.sources.isEmpty() || other.sources.any { it.sessionId in known } -> this
            sources.isEmpty() -> other
            else -> capabilityModelOf(
                if ((other.conditions.atUtcMillis ?: Long.MIN_VALUE) > (conditions.atUtcMillis ?: Long.MIN_VALUE)) {
                    other.conditions
                } else {
                    conditions
                },
                mergedPools(pools, other.pools),
                blendPool + other.blendPool,
                ModelFacts(
                    (sources + other.sources).sortedWith(compareBy({ it.startUtcMillis }, { it.sessionId })),
                    manoeuvres + other.manoeuvres,
                    gradeCorrected && other.gradeCorrected,
                    brakeConfirmed && other.brakeConfirmed,
                    driveConfirmed && other.driveConfirmed,
                ),
            )
        }
    }

    companion object {
        const val Format = "betterdriver-capability"
        const val Version = 1

        /** The model of conditions nothing was driven in: every limit unknown, so no advice leans on it. */
        fun unknown(conditions: Conditions): CapabilityModel = CapabilityModel(conditions, unknownEnvelope())
    }
}

/** What a model says besides its pools. */
internal class ModelFacts(
    val sources: List<CapabilitySource>,
    val manoeuvres: AxisCounts,
    val gradeCorrected: Boolean,
    val brakeConfirmed: Boolean,
    val driveConfirmed: Boolean,
)

/** The model of [pools] and [blendPool] in [conditions]: the envelope, its evidence and its version from them. */
internal fun capabilityModelOf(
    conditions: Conditions,
    pools: List<BandPool>,
    blendPool: AxisPool,
    facts: ModelFacts,
): CapabilityModel {
    val envelope = envelopeOf(pools, blendPool)
    return CapabilityModel(
        conditions = conditions,
        envelope = envelope,
        pools = pools,
        blendPool = blendPool,
        sources = facts.sources,
        manoeuvres = facts.manoeuvres,
        gradeCorrected = facts.gradeCorrected,
        brakeConfirmed = facts.brakeConfirmed,
        driveConfirmed = facts.driveConfirmed,
        blendDemonstrated = blendPool.count >= 2,
        evidence = axisEvidence(pools, envelope, facts.sources),
    )
}

private val versionJson = Json { encodeDefaults = true }

private const val HexRadix = 16
private const val HexDigits = 8
private const val UnsignedMask = 0xFFFFFFFFL

/**
 * A name for the content of [envelope]: the CRC-32 of its JSON, as eight hex digits. Two envelopes
 * with the same bands, limits and blend have the same; any other pair differs (but for the one in
 * four billion a checksum allows).
 */
fun envelopeVersion(envelope: GgvEnvelope): String {
    val crc = Crc32()
    crc.update(versionJson.encodeToString(GgvEnvelope.serializer(), envelope).encodeToByteArray())
    return (crc.value.toLong() and UnsignedMask).toString(HexRadix).padStart(HexDigits, '0')
}
