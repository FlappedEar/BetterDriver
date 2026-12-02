package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.io.Crc32
import com.flappedear.betterdriver.timing.geo.GeoPoint
import kotlin.math.roundToLong
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private const val HexRadix = 16
private const val CrcHexDigits = 8

/** Metres are hashed to the millimetre: far finer than any source, and safe from rounding in a file. */
private const val MillimetresPerMetre = 1000.0

/** Degrees are hashed to 1e-7, about a centimetre on the ground. */
private const val DegreeSteps = 1e7

private fun metres(v: Double): String = (v * MillimetresPerMetre).roundToLong().toString()

private fun degrees(v: Double): String = (v * DegreeSteps).roundToLong().toString()

/** Where the geometry of a venue came from (FBBD-511). */
@Serializable
enum class VenueSourceKind {
    /** Traced from an aerial image. */
    @SerialName("orthophoto")
    Orthophoto,

    /** Taken from the operator's own plan of the circuit. */
    @SerialName("operator-plan")
    OperatorPlan,

    /** Made from laps driven with the app. */
    @SerialName("driven")
    Driven,

    /** Drawn by hand. */
    @SerialName("manual")
    Manual,

    /** A made-up venue of the tests. */
    @SerialName("test")
    Test,
}

/**
 * One source of a venue's geometry (FBBD-511): what it is, who provided it, the date of the material
 * itself ([materialDate], the day the image was taken, as the provider states it; null when unknown) and
 * when it was fetched. [resolutionMeters] is the size of the smallest detail it shows and
 * [accuracyMeters] how far its positions may be off; both say how far advice may trust an edge.
 */
@Serializable
data class VenueSource(
    val kind: VenueSourceKind,
    val provider: String,
    val materialDate: String? = null,
    val fetchedUtcMillis: Long,
    val resolutionMeters: Double,
    val accuracyMeters: Double,
)

/** A junction of a venue: where corridors meet, in local metres (x east, y north) from the origin. */
@Serializable
data class VenueNode(val id: String, val x: Double, val y: Double) {
    init {
        require(isVenueId(id)) { "bad node id: $id" }
        require(x.isFinite() && y.isFinite()) { "node $id has no position" }
    }
}

/** What the edges of a corridor are known from (FBBD-511). */
@Serializable
enum class EdgeBasis {
    /** Read from an image or a plan. */
    @SerialName("image")
    Image,

    /** The widest the car has been seen to drive. */
    @SerialName("driven")
    Driven,

    /** A usual width was assumed; the real edges are not known. */
    @SerialName("assumed")
    Assumed,
}

/** What a corridor is for (FBBD-511). */
@Serializable
enum class CorridorKind {
    /** Part of the circuit. */
    @SerialName("track")
    Track,

    /** The pit lane, its entry or its exit: driven, but never part of a layout. */
    @SerialName("pit")
    Pit,

    /** A short connection that only some layouts use. */
    @SerialName("link")
    Link,
}

/** Which way a corridor may be driven; forward is from its first node to its second (FBBD-511). */
@Serializable
enum class CorridorDirections {
    @SerialName("both")
    Both,

    @SerialName("forward")
    Forward,

    @SerialName("backward")
    Backward,
}

/**
 * One stretch of surface between two junctions (FBBD-511). The centre line runs from [fromNode] to
 * [toNode] as stations a few metres apart ([xs], [ys], local metres); the first and the last station
 * sit on the two nodes. At each station [left] and [right] are the metres from the centre line to the
 * surface's own edges, both positive, left and right as seen driving from [fromNode] to [toNode]: the
 * car's real offset is measured against them and never moved onto the centre line. [edgeBasis] and
 * [accuracyMeters] say how much the edges can be trusted, [source] is the index of the
 * [VenueSource] they came from.
 */
@Serializable
data class VenueCorridor(
    val id: String,
    val fromNode: String,
    val toNode: String,
    val xs: List<Double>,
    val ys: List<Double>,
    val left: List<Double>,
    val right: List<Double>,
    val edgeBasis: EdgeBasis = EdgeBasis.Image,
    val accuracyMeters: Double,
    val kind: CorridorKind = CorridorKind.Track,
    val directions: CorridorDirections = CorridorDirections.Both,
    val source: Int = 0,
) {
    init {
        require(isVenueId(id)) { "bad corridor id: $id" }
        require(xs.size >= 2) { "corridor $id needs two stations" }
        require(ys.size == xs.size && left.size == xs.size && right.size == xs.size) {
            "corridor $id: stations and widths differ in number"
        }
        require((xs + ys).all { it.isFinite() }) { "corridor $id has a station without a position" }
        require((left + right).all { it.isFinite() && it > 0.0 }) { "corridor $id has an edge on the centre line" }
        require(accuracyMeters.isFinite() && accuracyMeters >= 0.0) { "corridor $id: bad accuracy" }
    }
}

/** Why a stretch of a corridor cannot be trusted (FBBD-511). */
@Serializable
enum class UncertainKind {
    /** The source does not show the surface there (trees, a bridge, shadow). */
    @SerialName("unreadable")
    Unreadable,

    /** There may be a chicane the source does not show; line advice is muted once the car drove there. */
    @SerialName("possible-chicane")
    PossibleChicane,

    /** The centre line is known but the edges are not; line advice is muted once the car drove there. */
    @SerialName("width-unknown")
    WidthUnknown,
}

/**
 * A stretch of corridor [corridorId], from [fromMeters] to [toMeters] along its centre line (in the
 * corridor's own order, from its first node), whose geometry is in doubt (FBBD-511).
 */
@Serializable
data class UncertainZone(
    val corridorId: String,
    val fromMeters: Double,
    val toMeters: Double,
    val kind: UncertainKind,
    val note: String = "",
) {
    init {
        require(fromMeters.isFinite() && toMeters.isFinite() && fromMeters <= toMeters) {
            "uncertain zone on $corridorId runs backwards"
        }
    }
}

/**
 * Everything the app knows offline about one venue (FBBD-511): every stretch of surface that can be
 * driven there, as corridors with their own edges between junctions, so that the layout driven and its
 * direction can be told from the fixes ([LayoutMatcher]) and the car's place across the track is known.
 * Geometry is in local metres around [origin] (x east, y north, a
 * [com.flappedear.betterdriver.timing.geo.LocalFrame]). [uncertain] lists the stretches the sources
 * could not settle.
 *
 * Everything made from the geometry later stores [geometryVersion] and is void when it differs.
 */
@Serializable
data class VenuePackage(
    val id: String,
    val name: String,
    val origin: GeoPoint,
    val sources: List<VenueSource> = emptyList(),
    val nodes: List<VenueNode>,
    val corridors: List<VenueCorridor>,
    val uncertain: List<UncertainZone> = emptyList(),
    val createdUtcMillis: Long = 0,
) {
    init {
        require(isVenueId(id)) { "bad venue id: $id" }
        val nodeIds = nodes.map { it.id }.toSet()
        val corridorIds = corridors.map { it.id }.toSet()
        require(nodeIds.size == nodes.size) { "venue $id: two nodes share an id" }
        require(corridorIds.size == corridors.size) { "venue $id: two corridors share an id" }
        corridors.forEach { c ->
            require(c.fromNode in nodeIds && c.toNode in nodeIds) { "corridor ${c.id} ends at an unknown node" }
            require(sources.isEmpty() || c.source in sources.indices) { "corridor ${c.id} names an unknown source" }
        }
        require(uncertain.all { it.corridorId in corridorIds }) { "venue $id: uncertain zone on an unknown corridor" }
    }

    /**
     * A hash of the geometry alone: the origin, the nodes, the corridors with their stations, edges,
     * kind and directions, and the uncertain zones, to the millimetre. The name, the sources, the
     * accuracies, the notes and the times are not in it, and neither is the order the nodes and
     * corridors are listed in, so it changes exactly when what can be driven changes.
     */
    val geometryVersion: String
        get() {
            val crc = Crc32()
            crc.update(canonicalGeometry().encodeToByteArray())
            return crc.value.toUInt().toString(HexRadix).padStart(CrcHexDigits, '0')
        }

    private fun canonicalGeometry(): String = buildString {
        append("origin ").append(degrees(origin.lat)).append(' ').append(degrees(origin.lon)).append('\n')
        nodes.sortedBy { it.id }.forEach { append("node ${it.id} ${metres(it.x)} ${metres(it.y)}\n") }
        corridors.sortedBy { it.id }.forEach { c ->
            append("corridor ${c.id} ${c.fromNode} ${c.toNode} ${c.kind.name} ${c.directions.name}\n")
            listOf(c.xs, c.ys, c.left, c.right).forEach { row ->
                append(row.joinToString(" ") { metres(it) }).append('\n')
            }
        }
        uncertain.map { "uncertain ${it.corridorId} ${metres(it.fromMeters)} ${metres(it.toMeters)} ${it.kind.name}\n" }
            .sorted().forEach { append(it) }
    }

}

/**
 * Ids of venues, nodes and corridors are letters, digits, '-' and '_' only: a venue id is a file name
 * ([VenueStore]) and corridor ids are joined into layout keys ([VenueLayout.key]).
 */
fun isVenueId(id: String): Boolean =
    id.isNotEmpty() && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_" }
