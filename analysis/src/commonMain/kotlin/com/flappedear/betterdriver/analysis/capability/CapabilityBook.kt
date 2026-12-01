package com.flappedear.betterdriver.analysis.capability

import kotlinx.serialization.Serializable

/**
 * Everything known of one car's capability (FBBD-512): one model per conditions
 * ([Conditions.key]), in the order of their keys. Conditions never lend to one another: rain after
 * a dry session finds no model, not the dry one, and the dry one stays as it is.
 */
@Serializable
data class CapabilityBook(
    val carId: String,
    val models: List<CapabilityModel> = emptyList(),
    val format: String = Format,
    val version: Int = Version,
) {
    /**
     * The model for exactly [conditions], or one whose limits are all unknown when nothing was
     * driven in them, so the caller always has an envelope and never a borrowed one.
     */
    fun modelFor(conditions: Conditions): CapabilityModel =
        stored(conditions) ?: CapabilityModel.unknown(conditions)

    /** The model kept for [conditions]; null when there is none. */
    fun stored(conditions: Conditions): CapabilityModel? = models.firstOrNull { it.conditions.key == conditions.key }

    /**
     * The book with [model] added: merged into the model of the same conditions
     * ([CapabilityModel.merged]) or kept beside the others. Models of other conditions are untouched.
     */
    fun with(model: CapabilityModel): CapabilityBook {
        val merged = stored(model.conditions)?.merged(model) ?: model
        val others = models.filter { it.conditions.key != model.conditions.key }
        return copy(models = (others + merged).sortedBy { it.conditions.key })
    }

    companion object {
        const val Format = "betterdriver-capability-book"
        const val Version = 1
    }
}
