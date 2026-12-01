package com.flappedear.betterdriver.timing.venue

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Format name in every venue file, so a stray JSON file is never read as a venue. */
const val VenueFileFormat = "betterdriver-venue"

/**
 * The one venue file version this build reads and writes (FBBD-511). A venue package is made by the
 * app from its sources and can be made again, so there is no reading of older or newer versions: any
 * other version is no venue.
 */
const val VenueFileVersion = 1

// Not pretty printed: a venue is thousands of stations, and one number per line helps nobody.
private val json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/** One venue package as a self-contained JSON file, with the format and version next to it (FBBD-511). */
object VenueJson {
    fun encode(venue: VenuePackage): String {
        val wrapped = JsonObject(
            mapOf(
                "format" to json.encodeToJsonElement(VenueFileFormat),
                "version" to json.encodeToJsonElement(VenueFileVersion),
                "venue" to json.encodeToJsonElement(venue),
            ),
        )
        return json.encodeToString(JsonObject.serializer(), wrapped)
    }

    /**
     * The venue in [text], or null for anything that is not a valid venue file of exactly
     * [VenueFileFormat] and [VenueFileVersion]. Never throws.
     */
    fun decodeOrNull(text: String): VenuePackage? = try {
        val root = json.parseToJsonElement(text).jsonObject
        val format = root["format"]?.jsonPrimitive?.takeIf { it.isString }?.content
        val version = root["version"]?.jsonPrimitive?.takeIf { !it.isString }?.intOrNull
        root["venue"]?.takeIf { format == VenueFileFormat && version == VenueFileVersion }
            ?.let { json.decodeFromJsonElement<VenuePackage>(it) }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        // Not a JSON object, or a venue that breaks its own rules (an edge on the centre line, an unknown node).
        null
    }
}
