@file:Suppress("MatchingDeclarationName") // The file is the mapping; the fetch is its one platform part.

package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.coach.CoachReference
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.venue.VenuePackage
import com.flappedear.betterdriver.timing.venue.VenueSource
import com.flappedear.betterdriver.timing.venue.VenueSourceKind
import com.flappedear.betterdriver.timing.venue.isVenueId
import com.flappedear.betterdriver.timing.venue.map.DefaultOrthoMetersPerPixel
import com.flappedear.betterdriver.timing.venue.map.GugikProvider
import com.flappedear.betterdriver.timing.venue.map.OrthoTile
import com.flappedear.betterdriver.timing.venue.map.mosaic
import com.flappedear.betterdriver.timing.venue.map.orthoTiles
import com.flappedear.betterdriver.timing.venue.map.venueFromTrace
import kotlin.math.abs
import kotlin.math.max

/**
 * Fetches one image of the map service and gives its colours, 0xRRGGBB row by row from the top
 * left, [OrthoTile.widthPx] by [OrthoTile.heightPx] of them; null when it could not be had. The
 * platform's part of the venue map: a request and a decoder.
 */
fun interface OrthoFetch {
    fun pixels(tile: OrthoTile): IntArray?
}

/**
 * The venue map of [track] (FBBD-515), made by the app itself: the national orthophoto around the
 * lap of [reference] (the fastest lap of earlier sessions there, which only says where to look),
 * fetched through [fetch], and the track's edges read from it. After this the venue is on the
 * device and nothing more is fetched.
 *
 * Null outside the orthophoto's country, without a start line (the reference's metres count from
 * it), when an image could not be fetched, or when too little of the lap can be read.
 */
@Suppress("ReturnCount") // Each thing missing is no map.
fun mapVenue(track: Track, reference: CoachReference, fetch: OrthoFetch, nowUtcMillis: Long): VenuePackage? {
    val origin = track.startFinish?.left ?: return null
    if (!inPoland(origin) || reference.xs.size != reference.ys.size) return null
    val trace = reference.xs.indices.map { Xy(reference.xs[it], reference.ys[it]) }
    val reach = (trace.maxOfOrNull { max(abs(it.x), abs(it.y)) } ?: return null) + MarginMeters
    // As fine as the image is, but no more pixels than a phone holds lightly: a long circuit is read coarser.
    val metersPerPixel = max(DefaultOrthoMetersPerPixel, 2 * reach / MaxSidePx)
    val tiles = orthoTiles(origin, reach, metersPerPixel)
    val images = tiles.map { it to (fetch.pixels(it) ?: return null) }
    val raster = mosaic(images, reach, metersPerPixel) ?: return null
    val source = VenueSource(
        VenueSourceKind.Orthophoto, GugikProvider, materialDate = null, fetchedUtcMillis = nowUtcMillis,
        resolutionMeters = metersPerPixel, accuracyMeters = OrthoAccuracyMeters,
    )
    return venueFromTrace(venueId(track), track.name, origin, raster, trace, source)
}

/** The venue id of [track]'s map: the track's own id after "track-"; a number of it where that is too long for one. */
fun venueId(track: Track): String =
    "track-${track.id}".takeIf(::isVenueId) ?: "track-${track.id.hashCode().toUInt()}"

/** Inside the box round Poland: where the national orthophoto has something to show. */
private fun inPoland(p: GeoPoint) = p.lat in PolandSouth..PolandNorth && p.lon in PolandWest..PolandEast

/** Looked at this far beyond the lap: the widest track and run-off, twice. */
private const val MarginMeters = 60.0

/** The image is at most this many pixels a side: 36 MB of colours. */
private const val MaxSidePx = 3000.0

/**
 * How well the orthophoto is placed on the ground, assumed: the service's standard product is
 * made to well under a metre, and nothing here has measured it.
 */
private const val OrthoAccuracyMeters = 1.0

private const val PolandSouth = 49.0
private const val PolandNorth = 54.9
private const val PolandWest = 14.1
private const val PolandEast = 24.2
