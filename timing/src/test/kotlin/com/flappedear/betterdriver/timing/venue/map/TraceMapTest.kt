@file:Suppress("MagicNumber") // A painted image of a made-up track.

package com.flappedear.betterdriver.timing.venue.map

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.UncertainKind
import com.flappedear.betterdriver.timing.venue.VenueGraph
import com.flappedear.betterdriver.timing.venue.VenueJson
import com.flappedear.betterdriver.timing.venue.VenueSource
import com.flappedear.betterdriver.timing.venue.VenueSourceKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The venue map read from an image along a driven line (FBBD-515). The image is painted here: a
 * made-up lap 12 m wide on grass, with a shadow across it and a paddock beside it. No real image
 * and no real place.
 */
class TraceMapTest {
    private val origin = GeoPoint(10.0, 10.0)
    private val source = VenueSource(VenueSourceKind.Test, "painted", null, 0, 0.5, 0.5)

    /** The true middle of the track, a point every half metre: two 300 m straights and two half circles of 60 m. */
    private val middle: List<Xy> = buildList {
        var x = -150.0
        var y = -60.0
        var heading = 0.0
        for ((meters, k) in listOf(300.0 to 0.0, 60 * PI to 1 / 60.0, 300.0 to 0.0, 60 * PI to 1 / 60.0)) {
            val steps = (meters / 0.5).toInt()
            val ds = meters / steps
            repeat(steps) {
                add(Xy(x, y))
                heading += k * ds
                x += ds * cos(heading)
                y += ds * sin(heading)
            }
        }
    }

    private var seed = 7L
    private fun noise(): Int {
        seed = seed * 6364136223846793005L + 1442695040888963407L
        return ((seed ushr 40) % 13).toInt() - 6
    }

    private fun grey(level: Int): Int = (level + noise()).coerceIn(0, 255).let { (it shl 16) or (it shl 8) or it }

    /** The painted image, half a metre a pixel: grass, then the track, a paddock and a shadow over them. */
    private val raster: VenueRaster by lazy {
        val mpp = 0.5
        val width = 900
        val height = 500
        val west = -225.0
        val north = 125.0
        val rgb = IntArray(width * height) { 0x4C7A3A + (noise() shl 8) }
        fun paint(x0: Double, y0: Double, x1: Double, y1: Double, colour: () -> Int) {
            for (row in ((north - y1) / mpp).toInt()..((north - y0) / mpp).toInt()) {
                for (col in ((x0 - west) / mpp).toInt()..((x1 - west) / mpp).toInt()) {
                    if (row in 0 until height && col in 0 until width) rgb[row * width + col] = colour()
                }
            }
        }
        // The paddock: tarmac from the track's outer edge 40 m out, beside 60 m of the first straight.
        paint(-60.0, -110.0, 0.0, -60.0) { grey(112) }
        for (p in middle) {
            for (dy in -12..12) for (dx in -12..12) {
                if (hypot(dx * mpp, dy * mpp) <= 6.0) {
                    val col = ((p.x - west) / mpp).toInt() + dx
                    val row = ((north - p.y) / mpp).toInt() + dy
                    rgb[row * width + col] = grey(110)
                }
            }
        }
        // A bridge's shadow across the second straight, 16 m of it.
        paint(40.0, 40.0, 56.0, 80.0) { grey(30) }
        VenueRaster(width, height, rgb, west, north, mpp)
    }

    /** A lap driven up to 2.5 m off the middle, a fix every 5 m. */
    private val trace: List<Xy> = middle.indices.step(10).map { i ->
        val a = middle[i]
        val b = middle[(i + 1) % middle.size]
        val d = hypot(b.x - a.x, b.y - a.y)
        val off = 2.5 * sin(i / 180.0)
        Xy(a.x - (b.y - a.y) / d * off, a.y + (b.x - a.x) / d * off)
    }

    private fun toMiddle(p: Xy) = middle.minOf { hypot(it.x - p.x, it.y - p.y) }

    @Test
    fun `the edges are the image's and the middle is between them, not where he drove`() {
        val venue = assertNotNull(venueFromTrace("painted", "Painted", origin, raster, trace, source))
        assertEquals(2, venue.corridors.size)
        var read = 0
        for (c in venue.corridors) {
            val zones = venue.uncertain.filter { it.corridorId == c.id }
            for (i in c.xs.indices) {
                val meters = i * 2.0
                if (zones.any { meters >= it.fromMeters - 16 && meters <= it.toMeters + 16 }) continue
                read++
                assertEquals(6.0, c.left[i], 0.8, "left at ${c.id} $meters m")
                assertEquals(6.0, c.right[i], 0.8, "right at ${c.id} $meters m")
                assertTrue(toMiddle(Xy(c.xs[i], c.ys[i])) < 0.8, "middle at ${c.id} $meters m")
            }
        }
        assertTrue(read > 400, "read $read stations")
        assertEquals(venue.sources.single().provider, "painted")
        // The map is a venue like any other: it is kept, read back and makes one lap each way.
        assertEquals(venue, VenueJson.decodeOrNull(VenueJson.encode(venue)))
        assertEquals(2, VenueGraph(venue).layouts().size)
    }

    @Test
    fun `a paddock and a shadow are marked, each as what it is`() {
        val venue = assertNotNull(venueFromTrace("painted", "Painted", origin, raster, trace, source))
        val kinds = venue.uncertain.map { it.kind }.toSet()
        assertEquals(setOf(UncertainKind.WidthUnknown, UncertainKind.Unreadable), kinds, venue.uncertain.toString())
        val paddock = venue.uncertain.filter { it.kind == UncertainKind.WidthUnknown }
        val shadow = venue.uncertain.filter { it.kind == UncertainKind.Unreadable }
        assertTrue(paddock.sumOf { it.toMeters - it.fromMeters } in 40.0..80.0, paddock.toString())
        assertTrue(shadow.sumOf { it.toMeters - it.fromMeters } in 10.0..30.0, shadow.toString())
        // Elsewhere nothing is marked: over nine tenths of the lap is read.
        val marked = venue.uncertain.sumOf { it.toMeters - it.fromMeters }
        assertTrue(marked < 0.1 * (600 + 120 * PI), "marked $marked m")
    }

    @Test
    fun `a line that is no lap or is not on a track gives no map`() {
        assertNull(venueFromTrace("x", "X", origin, raster, trace.take(60), source))
        val field = trace.map { Xy(it.x * 0.2, it.y * 0.2) }
        assertNull(venueFromTrace("x", "X", origin, raster, field, source))
    }

    @Test
    fun `the images asked for cover the place and go back together`() {
        val tiles = orthoTiles(origin, halfSizeMeters = 600.0, metersPerPixel = 0.25, tilePx = 2048)
        // 1200 m at a quarter metre is 4800 pixels: three images a side, the last 704 wide.
        assertEquals(9, tiles.size)
        assertEquals(listOf(2048, 2048, 704), tiles.take(3).map { it.widthPx })
        val first = tiles.first()
        assertTrue(first.url.startsWith(GugikOrthoWms + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=Raster"))
        // WMS 1.3.0 in EPSG:4326 writes the box south, west, north, east.
        val box = first.url.substringAfter("BBOX=").substringBefore("&").split(",").map { it.toDouble() }
        assertTrue(box[0] < box[2] && box[1] < box[3])
        assertTrue(abs(box[2] - first.north) < 1e-12 && abs(box[1] - first.west) < 1e-12)
        assertTrue(first.north > origin.lat && first.west < origin.lon)
        assertEquals(tiles[0].east, tiles[1].west, 1e-9)
        val small = orthoTiles(origin, halfSizeMeters = 2.0, metersPerPixel = 1.0, tilePx = 3)
        val painted = small.map { t -> t to IntArray(t.widthPx * t.heightPx) { t.row * 10 + t.col } }
        val whole = assertNotNull(mosaic(painted, 2.0, 1.0))
        assertEquals(4, whole.width)
        assertEquals(listOf(0, 0, 0, 1), (0 until 4).map { whole.rgb[it] })
        assertEquals(11, whole.at(1.5, -1.5))
        assertNull(mosaic(small.drop(1).map { it to IntArray(it.widthPx * it.heightPx) }, 2.0, 1.0))
    }
}
