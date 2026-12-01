package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.weather.SessionConditions
import com.flappedear.betterdriver.analysis.weather.Surface
import kotlinx.serialization.Serializable

/**
 * The conditions a capability model holds for (FBBD-512): what the car can do on a dry track on
 * one set of tyres says nothing about the rain or another set. [surface] as the weather has it
 * (FBBD-403), [tyre] the driver's own name for the set on the car (null when not told), the
 * temperatures where something gives them, and where all this comes from ([source], such as
 * "weather" or "driver") and for what moment ([atUtcMillis]).
 */
@Serializable
data class Conditions(
    val surface: Surface,
    val tyre: String? = null,
    val airC: Double? = null,
    val trackC: Double? = null,
    val tyreC: Double? = null,
    val source: String = "",
    val atUtcMillis: Long? = null,
) {
    /**
     * What tells one model from another: the surface and the tyre, such as "dry/semi-slick". The
     * temperatures are not in it: they drift through a day, and a model per degree would never
     * see a manoeuvre twice.
     */
    val key: String
        get() = surface.name.lowercase() + "/" +
            tyre.orEmpty().trim().lowercase().replace(Regex("\\s+"), "-").ifEmpty { NoTyre }

    companion object {
        /** The tyre part of a [key] when no tyre is named. */
        const val NoTyre = "-"

        /** [Conditions.source] of conditions read from the weather of a session. */
        const val SourceWeather = "weather"
    }
}

/**
 * The conditions of a session from its [weather] (FBBD-403), on [tyre], as of [atUtcMillis]: the
 * worst surface of the session and the mean air temperature. Null when the weather does not say
 * what the surface was, as a model must not be filed under a guess.
 */
fun conditionsOf(weather: SessionConditions, tyre: String?, atUtcMillis: Long): Conditions? =
    weather.surface?.let {
        Conditions(it, tyre, airC = weather.airMeanC, source = Conditions.SourceWeather, atUtcMillis = atUtcMillis)
    }
