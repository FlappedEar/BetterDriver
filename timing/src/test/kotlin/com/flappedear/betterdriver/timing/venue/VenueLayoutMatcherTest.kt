@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.TestVenues.drive
import com.flappedear.betterdriver.timing.venue.TestVenues.fixes
import com.flappedear.betterdriver.timing.venue.TestVenues.layout
import com.flappedear.betterdriver.timing.venue.TestVenues.route
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The [LayoutMatcher] on made-up venues (FBBD-511): which layout and which way round, the pits, a
 * change of layout, gaps in the fixes, a doubtful chicane and a detour.
 */
class VenueLayoutMatcherTest {
    private val graph = VenueGraph(TestVenues.fork())

    private fun run(fixes: List<VenueFix>, graph: VenueGraph = this.graph): List<LayoutState> {
        val matcher = LayoutMatcher(graph)
        return fixes.map(matcher::onFix)
    }

    private fun edge(text: String) = route(text).single()

    /** Index of the first truth sample on occurrence number [nth] (from 1) of [edge] in the drive. */
    private fun entered(truth: List<Truth>, edge: String, nth: Int): Int {
        var seen = 0
        return truth.indices.first { i ->
            val starts = truth[i].edge == edge(edge) && (i == 0 || truth[i - 1].edge != truth[i].edge)
            if (starts) seen++
            starts && seen == nth
        }
    }

    private fun assertDecides(vararg edges: String) {
        val truth = drive(graph, route(*edges, *edges), startAlong = 50.0)
        val states = run(fixes(graph, truth))
        val expected = layout(*edges)
        val split = entered(truth, edges[1], 1)
        val closed = entered(truth, edges[0], 2)

        // On the shared straight nothing is known: both variants fit.
        states.subList(0, split).forEach {
            assertEquals(LayoutStatus.Undecided, it.status)
            assertTrue(it.candidates >= 2)
            assertNull(it.layout)
        }
        // Well after the split only one layout fits, but the lap has not come round.
        val afterSplit = states[split + 100]
        assertEquals(LayoutStatus.Likely, afterSplit.status)
        assertEquals(expected, afterSplit.layout)
        assertEquals(1, afterSplit.candidates)
        // Decided only when the car is back where it began, and then for good.
        val first = states.indexOfFirst { it.status == LayoutStatus.Decided }
        assertTrue(first in closed..closed + 30, "decided at $first, the lap closed at $closed")
        states.drop(first).forEach {
            assertEquals(LayoutStatus.Decided, it.status)
            assertEquals(expected, it.layout)
            assertEquals(0, it.epoch)
            assertFalse(it.changed)
        }
        // Which way the car points is only known once it has moved a few metres.
        states.forEachIndexed { i, state ->
            if (i >= 10) assertEquals(truth[i].edge, state.position?.edge, "edge at fix $i")
            if (i >= 10) assertEquals(truth[i].alongMeters, state.position!!.alongMeters, 1.0)
        }
    }

    @Test
    fun `the long loop is decided when the lap closes`() = assertDecides("S>", "L>")

    @Test
    fun `the short link is the other layout`() = assertDecides("S>", "K>")

    @Test
    fun `the other way round is another layout again`() {
        assertDecides("S<", "L<")
        assertDecides("S<", "K<")
    }

    @Test
    fun `leaving the pits joins the lap and the pit exit is no part of the layout`() {
        val truth = drive(graph, route("P>", "L>", "S>", "L>", "S>"), speedMps = 20.0)
        val states = run(fixes(graph, truth))
        assertEquals(edge("P>"), states[5].position?.edge)
        assertEquals(LayoutStatus.Undecided, states[5].status)
        val closed = entered(truth, "L>", 2)
        val first = states.indexOfFirst { it.status == LayoutStatus.Decided }
        assertTrue(first in closed..closed + 30, "decided at $first, the lap closed at $closed")
        assertEquals(layout("S>", "L>"), states.last().layout)
        assertFalse(edge("P>") in states.last().layout!!)
        assertEquals(0, states.last().epoch)
    }

    @Test
    fun `a pit lane beside the straight does not take the car off its layout`() {
        // Twice past the pit exit on the straight, 14 m beside it, with a receiver good to 5 m.
        val truth = drive(graph, route("S>", "L>", "S>", "L>", "S>", "L>"), startAlong = 20.0)
        val states = run(fixes(graph, truth, sigma = 3.0, seed = 7, accuracy = 5.0))
        val first = states.indexOfFirst { it.status == LayoutStatus.Decided }
        assertTrue(first > 0)
        states.drop(first).forEach {
            assertEquals(LayoutStatus.Decided, it.status)
            assertEquals(layout("S>", "L>"), it.layout)
            assertNotNull(it.position)
        }
    }

    @Test
    fun `a change of layout drops the old one and decides the new one`() {
        val truth = drive(graph, route("S>", "L>", "S>", "L>", "S>", "K>", "S>", "K>", "S>", "K>"), startAlong = 50.0)
        val states = run(fixes(graph, truth))
        val turnedOff = entered(truth, "K>", 1)
        assertEquals(LayoutStatus.Decided, states[turnedOff].status)
        assertEquals(layout("S>", "L>"), states[turnedOff].layout)

        val changes = states.indices.filter { states[it].changed }
        assertEquals(1, changes.size)
        val change = changes.single()
        assertTrue(change in turnedOff..turnedOff + 50, "changed at $change, turned off at $turnedOff")
        assertEquals(1, states[change].epoch)
        assertEquals(0, states[change - 1].epoch)
        // The link is only in one layout this way round, so that one is likely at once.
        assertEquals(LayoutStatus.Likely, states[change].status)
        assertEquals(layout("S>", "K>"), states[change].layout)

        val closed = entered(truth, "S>", 4)
        val again = states.indices.first { it > change && states[it].status == LayoutStatus.Decided }
        assertTrue(again in closed..closed + 30, "decided at $again, the new lap closed at $closed")
        states.drop(again).forEach {
            assertEquals(LayoutStatus.Decided, it.status)
            assertEquals(layout("S>", "K>"), it.layout)
            assertEquals(1, it.epoch)
        }
    }

    @Test
    fun `a doubtful chicane mutes its own stretch and no other`() {
        val truth = drive(graph, route("S>", "L>", "S>", "L>"), startAlong = 50.0)
        val states = run(fixes(graph, truth))
        val before = states[truth.indexOfFirst { it.edge == edge("L>") && it.alongMeters > 250.0 }]
        assertFalse(before.mutes("L", 310.0, 350.0))
        assertTrue(before.mutedZones.isEmpty())

        val after = states[truth.indexOfFirst { it.edge == edge("L>") && it.alongMeters > 320.0 }]
        assertEquals(listOf(MutedZone("L", 300.0, 360.0, MuteReason.PossibleChicane)), after.mutedZones)
        val last = states.last()
        assertEquals(after.mutedZones, last.mutedZones)
        assertTrue(last.mutes("L", 310.0, 350.0))
        assertTrue(last.mutes("L", 250.0, 301.0))
        assertTrue(last.mutes("L", 400.0, 359.0))
        // Another corner complex further round the same lap, and the other corridors, are not muted.
        assertFalse(last.mutes("L", 500.0, 700.0))
        assertFalse(last.mutes("L", 361.0, 420.0))
        assertFalse(last.mutes("L", 0.0, 299.0))
        assertFalse(last.mutes("S", 300.0, 360.0))
        assertFalse(last.mutes("K", 300.0, 360.0))
        // Timing goes on through it: the place is known at every fix.
        states.forEachIndexed { i, state -> assertEquals(truth[i].alongMeters, state.position!!.alongMeters, 1.0) }
        assertEquals(LayoutStatus.Decided, last.status)
    }

    @Test
    fun `a doubtful stretch is muted the other way round too and an unreadable one is not`() {
        val venue = TestVenues.fork()
        val marked = venue.copy(
            uncertain = listOf(
                UncertainZone("L", 300.0, 360.0, UncertainKind.WidthUnknown),
                UncertainZone("S", 100.0, 150.0, UncertainKind.Unreadable),
            ),
        )
        val other = VenueGraph(marked)
        val truth = drive(other, route("S<", "L<"), startAlong = 50.0)
        val last = run(fixes(other, truth), other).last()
        assertEquals(listOf(MutedZone("L", 300.0, 360.0, MuteReason.WidthUnknown)), last.mutedZones)
    }

    @Test
    fun `a detour is timed through and mutes the stretch it left`() {
        // Halfway along the back straight the car goes 16 m to the right for 100 m: a chicane nobody drew.
        val swerve = { e: DirectedEdge, s: Double ->
            when {
                e != edge("L>") || s < 880.0 || s > 1020.0 -> 0.0
                s < 900.0 -> -16.0 * (s - 880.0) / 20.0
                s > 1000.0 -> -16.0 * (1020.0 - s) / 20.0
                else -> -16.0
            }
        }
        val truth = drive(graph, route("S>", "L>", "S>", "L>"), startAlong = 50.0, lateral = swerve)
        val states = run(fixes(graph, truth))

        // The place along the corridor is reported right through the detour, on the same edge.
        states.forEachIndexed { i, state ->
            assertEquals(truth[i].edge, state.position?.edge, "edge at fix $i")
            assertEquals(truth[i].alongMeters, state.position!!.alongMeters, 2.0)
        }
        val beside = states.indices.filter { states[it].detour }
        assertTrue(beside.isNotEmpty() && beside.all { truth[it].alongMeters in 880.0..1020.0 })
        assertTrue(states[beside.first() + 5].position!!.outsideMeters > 10.0)
        assertEquals(-16.0, states[beside.first() + 10].position!!.lateralMeters, 0.5)
        assertTrue(states.none { it.changed })

        val zone = states.last().mutedZones.single { it.reason == MuteReason.Detour }
        assertEquals("L", zone.corridorId)
        assertTrue(zone.fromMeters in 865.0..895.0 && zone.toMeters in 1005.0..1035.0, "muted $zone")
        // Until the car is back nothing is muted; afterwards that stretch is, and no other. The same
        // detour on the next lap is the same zone.
        assertTrue(states[beside.first() + 10].mutedZones.none { it.reason == MuteReason.Detour })
        val last = states.last()
        assertTrue(last.mutes("L", 900.0, 1000.0))
        assertTrue(last.mutes("L", 1030.0, 1100.0) || last.mutes("L", 1000.0, 1100.0))
        assertFalse(last.mutes("L", 1100.0, 1300.0))
        assertFalse(last.mutes("L", 500.0, 800.0))
        assertFalse(last.mutes("S", 0.0, 400.0))
        assertEquals(LayoutStatus.Decided, last.status)
        assertEquals(layout("S>", "L>"), last.layout)
    }

    @Test
    fun `a short gap carries on and a long gap finds the place again on the same layout`() {
        val truth = drive(graph, route("S>", "L>", "S>", "L>", "S>", "L>"), startAlong = 50.0)
        val lap3 = entered(truth, "L>", 3)
        for (seconds in listOf(2, 4, 20)) {
            val from = lap3 + 100
            val to = from + seconds * 10
            val kept = truth.filterIndexed { i, _ -> i < from || i >= to }
            val states = run(fixes(graph, kept))
            val back = states[from]
            assertEquals(LayoutStatus.Decided, states[from - 1].status)
            assertFalse(states[from - 1].lost)
            assertTrue(back.lost, "lost after $seconds s")
            assertEquals(1, states.count { it.lost })
            assertEquals(LayoutStatus.Decided, back.status)
            assertEquals(layout("S>", "L>"), back.layout)
            assertEquals(kept[from].edge, back.position?.edge)
            assertEquals(kept[from].alongMeters, back.position!!.alongMeters, 1.0)
            assertTrue(states.all { it.epoch == 0 && !it.changed })
            assertEquals(LayoutStatus.Decided, states.last().status)
        }
    }

    @Test
    fun `a short gap over a junction still follows the car`() {
        val truth = drive(graph, route("S>", "L>", "S>", "L>", "S>", "K>", "S>", "K>"), startAlong = 50.0)
        val from = entered(truth, "K>", 1) - 30
        val kept = truth.filterIndexed { i, _ -> i < from || i >= from + 40 }
        val states = run(fixes(graph, kept))
        assertTrue(states[from].lost)
        assertEquals(edge("K>"), kept[from].edge)
        val found = states.indices.first { it >= from && states[it].position?.edge == edge("K>") }
        assertTrue(found <= from + 20, "on the link at $found, back at $from")
        assertEquals(1, states.count { it.changed })
        assertEquals(layout("S>", "K>"), states.last().layout)
        assertEquals(LayoutStatus.Decided, states.last().status)
    }

    @Test
    fun `after a long gap on another layout the old one is dropped`() {
        val truth = drive(graph, route("S>", "L>", "S>", "L>", "S>", "K>", "S>", "K>", "S>"), startAlong = 50.0)
        val from = entered(truth, "S>", 3) + 20
        val to = entered(truth, "K>", 1) + 100
        val kept = truth.filterIndexed { i, _ -> i < from || i >= to }
        val states = run(fixes(graph, kept))
        assertEquals(LayoutStatus.Decided, states[from - 1].status)
        assertTrue(states[from].lost)
        val change = states.indexOfFirst { it.changed }
        assertTrue(change in from..from + 30, "changed at $change, back at $from")
        assertEquals(1, states.count { it.changed })
        assertEquals(1, states[change].epoch)
        assertTrue(states.drop(from).none { it.layout == layout("S>", "L>") })
        assertEquals(LayoutStatus.Decided, states.last().status)
        assertEquals(layout("S>", "K>"), states.last().layout)
        assertEquals(1, states.last().epoch)
    }

    @Test
    fun `a car off the venue is off and keeps its layout for when it is back`() {
        val truth = drive(graph, route("S>", "L>", "S>", "L>"), startAlong = 50.0)
        val lap = fixes(graph, truth)
        val away = graph.frame.toGeo(Xy(200.0, -400.0))
        val t0 = lap.last().tMicros
        val parked = (1..50).map { VenueFix(t0 + it * 100_000L, away.lat, away.lon) }
        val restart = parked.last().tMicros + 100_000L
        val again = fixes(graph, drive(graph, route("S>", "L>"), startAlong = 50.0, startMicros = restart))
        val matcher = LayoutMatcher(graph)
        val far = LayoutMatcher(graph).onFix(parked.first())
        assertEquals(LayoutStatus.Off, far.status)
        assertNull(far.position)
        assertNull(far.layout)

        val states = (lap + parked + again).map(matcher::onFix)
        assertEquals(LayoutStatus.Decided, states[lap.size - 1].status)
        val off = states[lap.size + parked.size - 1]
        assertEquals(LayoutStatus.Off, off.status)
        assertNull(off.position)
        assertEquals(layout("S>", "L>"), off.layout)
        assertEquals(LayoutStatus.Decided, states.last().status)
        assertEquals(0, states.last().epoch)
        assertTrue(states.none { it.changed })
    }

    @Test
    fun `the same fixes give the same states`() {
        val truth = drive(graph, route("P>", "L>", "S>", "L>", "S>", "K>", "S>", "K>"))
        val noisy = fixes(graph, truth, sigma = 1.5, seed = 42)
        assertEquals(run(noisy), run(noisy))
        // A fix that is not later than the one before changes nothing.
        val matcher = LayoutMatcher(graph)
        val state = noisy.take(200).map(matcher::onFix).last()
        assertEquals(state, matcher.onFix(noisy[150]))
        assertEquals(state, matcher.onFix(noisy[199]))
    }

    @Test
    fun `the car's real offset from the centre line is reported`() {
        for (way in listOf(route("S>", "L>", "S>", "K>"), route("S<", "L<", "S<", "K<"))) {
            val truth = drive(graph, way, startAlong = 50.0, lateral = { _, _ -> 2.0 })
            val states = run(fixes(graph, truth))
            var worst = 0.0
            states.forEachIndexed { i, state ->
                val position = state.position!!
                if (position.edge == truth[i].edge) worst = maxOf(worst, abs(position.lateralMeters - 2.0))
                if (position.edge == truth[i].edge) assertEquals(0.0, position.outsideMeters)
            }
            assertTrue(worst < 0.3, "offset off by $worst m")
            assertTrue(states.indices.count { states[it].position!!.edge != truth[it].edge } < 20)
        }
    }
}
