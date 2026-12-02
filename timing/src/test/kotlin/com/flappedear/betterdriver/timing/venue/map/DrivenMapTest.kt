@file:Suppress("MagicNumber") // Laps of a made-up track.

package com.flappedear.betterdriver.timing.venue.map

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.EdgeBasis
import com.flappedear.betterdriver.timing.venue.VenueGraph
import com.flappedear.betterdriver.timing.venue.VenueSource
import com.flappedear.betterdriver.timing.venue.VenueSourceKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The venue map made from driven laps (FBBD-521): a made-up lap of two 300 m straights and two half
 * circles of 60 m, driven at different offsets from its middle. No real place.
 */
class DrivenMapTest {
    private val origin = GeoPoint(10.0, 10.0)
    private val source = VenueSource(VenueSourceKind.Driven, "laps", null, 0, 2.0, 0.5)

    /** The lap [offset] metres left of the middle (right when negative), a point every [step] metres of the middle. */
    private fun lap(offset: Double, step: Double = 5.0, shift: Xy = Xy(0.0, 0.0)): List<Xy> {
        val bend = 60 * PI
        val length = 2 * (300 + bend)
        return (0 until (length / step).toInt()).map { k ->
            val s = k * step
            // The middle and its heading: along y = -60, round (150, 0), back along y = 60, round (-150, 0).
            val (p, heading) = when {
                s < 300 -> Xy(-150 + s, -60.0) to 0.0
                s < 300 + bend -> ((s - 300) / 60).let { a -> Xy(150 + 60 * sin(a), -60 * cos(a)) to a }
                s < 600 + bend -> Xy(150 - (s - 300 - bend), 60.0) to PI
                else -> ((s - 600 - bend) / 60).let { a -> Xy(-150 - 60 * sin(a), 60 * cos(a)) to PI + a }
            }
            Xy(p.x - sin(heading) * offset + shift.x, p.y + cos(heading) * offset + shift.y)
        }
    }

    @Test
    fun edgesAreTheWidestDrivenPlusHalfACar() {
        val laps = listOf(lap(0.0), lap(2.0), lap(-3.0), lap(1.0))
        val venue = assertNotNull(venueFromLaps("sim", "Sim", origin, lap(0.0, step = 1.0), laps, source))
        assertTrue(venue.corridors.all { it.edgeBasis == EdgeBasis.Driven })
        val left = venue.corridors.flatMap { it.left }
        val right = venue.corridors.flatMap { it.right }
        // Where a straight meets a bend the smoothed centre lap leaves the middle a little.
        assertEquals(3.5, left.sorted()[left.size / 2], 0.1)
        assertEquals(4.5, right.sorted()[right.size / 2], 0.1)
        val all = left + right
        assertTrue(all.all { it > 3.2 && it < 4.8 }, "edges ${all.min()}..${all.max()}")
        // The corridors make one loop, either way round, as the layout matcher wants.
        assertEquals(2, VenueGraph(venue).layouts().size)
    }

    @Test
    fun aLapInAnotherFrameIsLeftOut() {
        val laps = listOf(lap(0.0), lap(1.0), lap(-1.0), lap(0.0, shift = Xy(120.0, 0.0)))
        val venue = assertNotNull(venueFromLaps("sim", "Sim", origin, lap(0.0), laps, source))
        val widest = venue.corridors.flatMap { it.left + it.right }.max()
        assertTrue(abs(widest - 2.5) < 0.5, "widest $widest")
    }

    @Test
    fun aLoopWithFewerStationsThanTheSearchReach() {
        // 33 stations against a search reach of 40 either way (Codex review of #638).
        val coarse = DrivenMapOptions(stationMeters = 30.0, smoothStations = 1, maxApartMeters = 40.0)
        val laps = listOf(lap(0.0), lap(1.0), lap(-1.0))
        assertNotNull(venueFromLaps("sim", "Sim", origin, lap(0.0), laps, source, coarse))
    }

    @Test
    fun tooFewLapsIsNoMap() {
        assertNull(venueFromLaps("sim", "Sim", origin, lap(0.0), listOf(lap(0.0), lap(1.0)), source))
        assertNull(venueFromLaps("sim", "Sim", origin, lap(0.0).take(20), List(5) { lap(0.0) }, source))
    }
}
