@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.TestVenues.layout
import com.flappedear.betterdriver.timing.venue.TestVenues.route
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The venue as a directed graph, and its layouts (FBBD-511). */
class VenueGraphTest {
    private val graph = VenueGraph(TestVenues.fork())

    private fun edge(text: String) = route(text).single()

    @Test
    fun `a corridor is an edge each way it may be driven`() {
        assertEquals(route("S>", "S<", "K>", "K<", "L>", "L<", "P>").toSet(), graph.edges.toSet())
        assertEquals("A", graph.startNode(edge("S>")))
        assertEquals("B", graph.endNode(edge("S>")))
        assertEquals("B", graph.startNode(edge("S<")))
        assertEquals(route("S<", "K>", "L>").toSet(), graph.outgoing("B").toSet())
        assertEquals(route("P>"), graph.outgoing("P0"))
    }

    @Test
    fun `the car goes on along every edge but the way back`() {
        assertEquals(route("K>", "L>").toSet(), graph.next(edge("S>")).toSet())
        assertEquals(route("S>", "L<").toSet(), graph.next(edge("K>")).toSet())
        // The pit exit is one way: nobody drives into it from the track.
        assertEquals(route("S<", "K>", "L>").toSet(), graph.next(edge("P>")).toSet())
        assertEquals(route("K<", "L<").toSet(), graph.next(edge("S<")).toSet())
    }

    @Test
    fun `a backward edge is the corridor reversed with left and right swapped`() {
        val forward = graph.geometry(edge("S>"))
        val backward = graph.geometry(edge("S<"))
        assertEquals(400.0, forward.lengthMeters, 1e-9)
        assertEquals(forward.lengthMeters, backward.lengthMeters, 1e-9)
        assertEquals(forward.station(0), backward.station(backward.stations - 1))
        assertEquals(6.0, forward.leftAt(0))
        assertEquals(4.0, forward.rightAt(0))
        assertEquals(4.0, backward.leftAt(0))
        assertEquals(6.0, backward.rightAt(0))
        assertEquals(100.0, graph.corridorMeters(edge("S<"), 300.0), 1e-9)

        // A point 2 m north of the straight is left of travel eastwards and right of travel westwards.
        val there = forward.project(Xy(100.0, 2.0))
        val back = backward.project(Xy(100.0, 2.0))
        assertEquals(100.0, there.alongMeters, 1e-9)
        assertEquals(2.0, there.lateralMeters, 1e-9)
        assertEquals(300.0, back.alongMeters, 1e-9)
        assertEquals(-2.0, back.lateralMeters, 1e-9)
        assertEquals(0.0, there.outsideMeters)
        assertEquals(3.0, forward.project(Xy(100.0, -7.0)).outsideMeters, 1e-9)
        assertEquals(1.0, backward.project(Xy(100.0, 7.0)).outsideMeters, 1e-9)
    }

    @Test
    fun `projection stays inside its window`() {
        val loop = graph.geometry(edge("L>"))
        val far = loop.pointAt(1500.0)
        assertTrue(abs(loop.project(far).alongMeters - 1500.0) < 1e-6)
        assertTrue(loop.project(far, 0.0, 100.0).alongMeters <= 100.0)
    }

    @Test
    fun `layouts are the simple cycles without the pits, each way round`() {
        val expected = setOf(
            layout("S>", "K>"), layout("S>", "L>"), layout("K<", "S<"), layout("L<", "S<"),
            layout("K>", "L<"), layout("L>", "K<"),
        )
        assertEquals(expected, graph.layouts().toSet())
        assertEquals(expected.size, graph.layouts().size)
        assertTrue(graph.layoutsComplete)
        assertTrue(graph.layouts().none { DirectedEdge("P", true) in it })
    }

    @Test
    fun `a layout is the same wherever it is taken to start and another one the other way round`() {
        val a = VenueLayout.of(route("S>", "L>"))
        val b = VenueLayout.of(route("L>", "S>"))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertEquals(a.key, b.key)
        assertEquals(a.edges, b.edges)
        assertNotEquals(a, a.reversed())
        assertEquals(layout("L<", "S<"), a.reversed())
        assertEquals(a, a.reversed().reversed())
        assertFalse(VenueLayout.of(route("S>", "K>", "L>")) == VenueLayout.of(route("S>", "L>", "K>")))
        assertEquals(VenueLayout.of(route("S>", "K>", "L>")), VenueLayout.of(route("K>", "L>", "S>")))
    }

    @Test
    fun `a one way venue has one layout`() {
        val venue = TestVenues.fork()
        val oneWay = venue.copy(corridors = venue.corridors.map { it.copy(directions = CorridorDirections.Forward) })
        val layouts = VenueGraph(oneWay).layouts().toSet()
        assertEquals(setOf(layout("S>", "K>"), layout("S>", "L>")), layouts)
    }
}
