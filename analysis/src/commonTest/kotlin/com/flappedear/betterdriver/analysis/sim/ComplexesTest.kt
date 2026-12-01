@file:Suppress("MagicNumber") // Made-up laps.

package com.flappedear.betterdriver.analysis.sim

import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Cutting a lap into complexes (FBBD-513). Made-up laps only. */
class ComplexesTest {
    private fun stadium(straight: Double, radius: Double = 50.0): Corridor {
        val half = Piece(PI * radius, 1 / radius)
        val centre = road(listOf(Piece(straight), half, Piece(straight), half), closed = true)
        return Corridor(centre, DoubleArray(centre.size) { 5.0 }, DoubleArray(centre.size) { 5.0 })
    }

    @Test
    fun twoBendsFarApartAreTwoComplexes() {
        val lap = stadium(300.0)
        val found = findComplexes(lap)
        assertEquals(2, found.size)
        for (c in found) {
            assertEquals(1, c.corners)
            // 100 m before the bend, 120 m after it, timed to the middle of the next bend.
            val bendStart = c.lapStation(50, lap.size)
            assertTrue(abs(lap.centre.curvature[(bendStart + 8) % lap.size]) > 0.015, "the bend starts 100 m in")
            val meters = c.stretch.centre.along
            assertEquals(100.0 + PI * 50 + 120.0, meters[c.span.gate], 12.0)
            assertEquals(100.0 + PI * 50 + 300.0 + PI * 25, meters[c.span.horizon], 12.0)
            assertTrue(c.span.horizon < c.stretch.size)
        }
        assertTrue(found[0].firstStation < found[1].firstStation)
    }

    @Test
    fun bendsCloseTogetherAreOneComplex() {
        val found = findComplexes(stadium(60.0))
        assertEquals(1, found.size)
        assertEquals(2, found.single().corners)
    }

    @Test
    fun aCircleHasNone() {
        val centre = circle(60.0)
        val lap = Corridor(centre, DoubleArray(centre.size) { 5.0 }, DoubleArray(centre.size) { 5.0 })
        assertTrue(findComplexes(lap).isEmpty())
    }

    @Test
    fun aMapsUnevenStationsAreMadeEven() {
        val lap = stadium(300.0)
        // Every third station, then every one: uneven as a drawn map is.
        val keep = (0 until lap.size).filter { it < lap.size / 2 || it % 3 == 0 }
        fun pick(of: DoubleArray) = DoubleArray(keep.size) { of[keep[it]] }
        val even = evenCorridor(pick(lap.centre.x), pick(lap.centre.y), pick(lap.left), pick(lap.right), closed = true)
        assertEquals(lap.centre.length, even.centre.length, 2.0)
        val spacing = even.centre.lengths
        assertTrue(spacing.max() - spacing.min() < 0.1, "spacing ${spacing.min()}..${spacing.max()}")
        assertEquals(2, findComplexes(even).size)
    }
}
