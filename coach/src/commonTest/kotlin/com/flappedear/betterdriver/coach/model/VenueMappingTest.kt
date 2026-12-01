@file:Suppress("MagicNumber") // A painted image of a made-up track at an invented place.

package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.coach.CoachReference
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackLine
import com.flappedear.betterdriver.timing.venue.VenueGraph
import com.flappedear.betterdriver.timing.venue.VenueSourceKind
import com.flappedear.betterdriver.timing.venue.map.OrthoTile
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The venue map the app makes for itself (FBBD-515), with a painted map service: the made-up lap
 * of [ModelTrack] as grey on green, put at an invented place inside the orthophoto's country. No
 * real image, no real track.
 */
class VenueMappingTest {
    private val start = GeoPoint(52.0, 19.0)
    private val frame = LocalFrame(start)
    private val track = Track(
        "painted-lap", "Painted lap", start,
        startFinish = TrackLine(start, GeoPoint(start.lat + 0.0001, start.lon)),
    )
    private val lap = ModelTrack.lap.corridor

    /** The lap as earlier sessions' reference has it: metres from the start line's left end, 2 m off the middle. */
    private val reference: CoachReference by lazy {
        val driven = lap.line(DoubleArray(lap.size) { 2.0 })
        CoachReference(
            trackId = track.id, trackRevision = track.revision, lapSession = "earlier", lapNumber = 1,
            lapMicros = 60_000_000,
            xs = driven.x.toList(), ys = driven.y.toList(), timesMicros = List(lap.size) { it * 90_000L },
            speedsKmh = List(lap.size) { 80.0 }, corners = emptyList(), targets = emptyList(),
            sessions = listOf("earlier"),
        )
    }

    /** Where the painted track is, as cells of half a metre. */
    private val painted: Set<Long> by lazy {
        val cells = HashSet<Long>()
        for (i in 0 until lap.size) for (k in 0 until 4) {
            val j = (i + 1) % lap.size
            val x = lap.centre.x[i] + (lap.centre.x[j] - lap.centre.x[i]) * k / 4
            val y = lap.centre.y[i] + (lap.centre.y[j] - lap.centre.y[i]) * k / 4
            for (dy in -12..12) for (dx in -12..12) {
                if (hypot(dx * 0.5, dy * 0.5) <= 6.0) cells += cell(x + dx * 0.5, y + dy * 0.5)
            }
        }
        cells
    }

    private fun cell(x: Double, y: Double): Long =
        (floor(x / 0.5).toLong() shl 32) xor (floor(y / 0.5).toLong() and 0xFFFFFFFFL)

    private var asked = 0

    /** The map service: each image painted from where its corners are. */
    private val service = OrthoFetch { tile -> asked++; paint(tile) }

    private fun paint(tile: OrthoTile): IntArray {
        val nw = frame.toXy(GeoPoint(tile.north, tile.west))
        val se = frame.toXy(GeoPoint(tile.south, tile.east))
        val sx = (se.x - nw.x) / tile.widthPx
        val sy = (nw.y - se.y) / tile.heightPx
        return IntArray(tile.widthPx * tile.heightPx) { p ->
            val at = Xy(nw.x + (p % tile.widthPx + 0.5) * sx, nw.y - (p / tile.widthPx + 0.5) * sy)
            if (cell(at.x, at.y) in painted) 0x707074 else 0x4C7A3A
        }
    }

    @Test
    fun theAppMakesItsOwnMapFromTheLapOfEarlierSessions() {
        val venue = assertNotNull(mapVenue(track, reference, service, nowUtcMillis = 1_000))
        assertTrue(asked >= 1)
        assertEquals("track-painted-lap", venue.id)
        val source = venue.sources.single()
        assertEquals(VenueSourceKind.Orthophoto, source.kind)
        assertEquals(1_000, source.fetchedUtcMillis)
        assertTrue(source.resolutionMeters in 0.25..0.6)
        // The road is the image's 12 m, not the line that was driven 2 m off its middle.
        val widths = venue.corridors.flatMap { c -> c.left.indices.map { c.left[it] + c.right[it] } }
        assertEquals(12.0, widths.sorted()[widths.size / 2], 1.0)
        assertTrue(venue.uncertain.isEmpty(), venue.uncertain.toString())
        // And it is a venue the model line can work on: one lap, with its complexes.
        val graph = VenueGraph(venue)
        val model = assertNotNull(ModelLap.of(graph, graph.layouts().first()))
        assertEquals(ModelTrack.lap.lengthMeters, model.lengthMeters, 15.0)
        assertEquals(4, model.complexes.size)
    }

    @Test
    fun noNetworkOrAnotherCountryIsNoMap() {
        assertNull(mapVenue(track, reference, { null }, 0))
        val abroad = GeoPoint(10.0, 10.0)
        val elsewhere = track.copy(center = abroad, startFinish = TrackLine(abroad, GeoPoint(10.0001, 10.0)))
        var calls = 0
        assertNull(mapVenue(elsewhere, reference, { calls++; null }, 0))
        assertEquals(0, calls)
    }
}
