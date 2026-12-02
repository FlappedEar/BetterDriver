@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.TestVenues.drive
import com.flappedear.betterdriver.timing.venue.TestVenues.fixes
import com.flappedear.betterdriver.timing.venue.TestVenues.layout
import com.flappedear.betterdriver.timing.venue.TestVenues.route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The [LayoutMatcher] with noisy fixes (FBBD-511): strands closer together than the position error,
 * no wrong layout over many runs of noise, and what a fix costs in time.
 */
class VenueMatcherNoiseTest {
    private val fork = VenueGraph(TestVenues.fork())
    private val strands = VenueGraph(TestVenues.strands())

    private fun run(graph: VenueGraph, fixes: List<VenueFix>): List<LayoutState> {
        val matcher = LayoutMatcher(graph)
        return fixes.map(matcher::onFix)
    }

    @Test
    fun `strands closer together than the position error stay open until they part`() {
        val truth = drive(strands, route("S>", "P1>", "S>", "P1>", "S>"), startAlong = 20.0)
        val expected = layout("S>", "P1>")
        // The strands start to part about 300 m after the junction; up to there they are 6 m apart.
        val p1 = DirectedEdge("P1", true)
        val together = truth.indices.filter { truth[it].edge == p1 && truth[it].alongMeters < 280.0 }
        val firstLap = together.filter { it < truth.size / 2 }
        var decidedRuns = 0
        for (seed in 1L..20L) {
            val states = run(strands, fixes(strands, truth, sigma = 5.0, seed = seed, accuracy = 5.0))
            firstLap.forEach {
                assertEquals(LayoutStatus.Undecided, states[it].status, "seed $seed fix $it")
                assertTrue(states[it].candidates >= 2)
            }
            // Never the strand that was not driven, on any lap.
            assertTrue(states.none { it.layout != null && it.layout != expected }, "seed $seed")
            if (states.last().status == LayoutStatus.Decided) decidedRuns++
        }
        assertEquals(20, decidedRuns)
    }

    @Test
    fun `with a good receiver the strand driven is decided once the lap closes`() {
        for (strand in listOf("P1>", "P2>")) {
            val truth = drive(strands, route("S>", strand, "S>", strand, "S>"), startAlong = 20.0)
            val closed = truth.indices
                .first { it > 0 && truth[it].edge.corridorId == "S" && truth[it - 1].edge.corridorId != "S" }
            for (seed in 1L..10L) {
                val states = run(strands, fixes(strands, truth, sigma = 1.0, seed = seed, accuracy = 1.0))
                val first = states.indexOfFirst { it.status == LayoutStatus.Decided }
                assertTrue(first in closed..closed + 50, "seed $seed: decided at $first, lap closed at $closed")
                assertTrue(states.none { it.layout != null && it.layout != layout("S>", strand) }, "seed $seed")
                assertTrue(states.drop(first).all { it.status == LayoutStatus.Decided && it.epoch == 0 })
            }
        }
    }

    @Test
    fun `noisy fixes never confirm a wrong layout`() {
        val drives = listOf(
            route("S>", "L>") to fork, route("S>", "K>") to fork, route("S<", "L<") to fork,
            route("S<", "K<") to fork, route("K>", "L<") to fork,
            route("S>", "P1>") to strands, route("S>", "P2>") to strands, route("P1<", "S<") to strands,
        )
        var wrong = 0
        var changes = 0
        var undecided = 0
        var runs = 0
        for ((lap, graph) in drives) {
            val truth = drive(graph, lap + lap + lap + lap.take(1), startAlong = 30.0)
            val expected = VenueLayout.of(lap)
            for (seed in 1L..25L) {
                val states = run(graph, fixes(graph, truth, sigma = 1.5, seed = seed))
                wrong += states.count { it.status == LayoutStatus.Decided && it.layout != expected }
                changes += states.count { it.changed }
                if (states.last().status != LayoutStatus.Decided) undecided++
                runs++
            }
        }
        println("layout matcher, 1.5 m noise: $runs runs, $wrong wrong, $changes changed, $undecided undecided")
        assertEquals(0, wrong)
        assertEquals(0, changes)
        assertEquals(0, undecided)
    }

    @Test
    fun `a phone's fixes once a second decide the layout too`() {
        var decided = 0
        for (lap in listOf(route("S>", "L>"), route("S>", "K>"), route("S<", "K<"))) {
            val truth = drive(fork, lap + lap + lap + lap.take(1), hz = 1.0, startAlong = 30.0)
            for (seed in 1L..20L) {
                val states = run(fork, fixes(fork, truth, sigma = 3.0, seed = seed, accuracy = 3.0))
                val expected = VenueLayout.of(lap)
                assertTrue(states.none { it.status == LayoutStatus.Decided && it.layout != expected }, "seed $seed")
                assertTrue(states.none { it.lost || it.changed })
                if (states.last().status == LayoutStatus.Decided) decided++
            }
        }
        assertEquals(60, decided)
    }

    @Test
    fun `a receiver that is a few metres off all lap long changes nothing`() {
        for (lap in listOf(route("S>", "L>"), route("S>", "K>"), route("S<", "L<"))) {
            val truth = drive(fork, lap + lap + lap + lap.take(1), startAlong = 30.0)
            for (seed in 1L..10L) {
                // 4 m to the north-east the whole time, and the usual noise on top.
                val shifted = truth.map { it.copy(xy = it.xy + Xy(2.8, 2.8)) }
                val states = run(fork, fixes(fork, shifted, sigma = 1.5, seed = seed))
                val expected = VenueLayout.of(lap)
                assertTrue(states.none { it.status == LayoutStatus.Decided && it.layout != expected }, "seed $seed")
                assertEquals(LayoutStatus.Decided, states.last().status, "seed $seed")
                assertTrue(states.none { it.changed || it.status == LayoutStatus.Off })
                assertTrue(states.last().mutedZones.none { it.reason == MuteReason.Detour }, "seed $seed")
            }
        }
    }

    @Test
    fun `a pit exit start with noise decides the layout driven`() {
        for (seed in 1L..20L) {
            val truth = drive(fork, route("P>", "K>", "S>", "K>", "S>", "K>"), speedMps = 20.0)
            val states = run(fork, fixes(fork, truth, sigma = 1.5, seed = seed))
            val expected = layout("S>", "K>")
            assertTrue(states.none { it.status == LayoutStatus.Decided && it.layout != expected }, "seed $seed")
            assertEquals(LayoutStatus.Decided, states.last().status, "seed $seed")
        }
    }

    @Test
    fun `a fix takes far less than a millisecond`() {
        val lengths = fork.venue.corridors.sumOf { fork.geometry(DirectedEdge(it.id, true)).lengthMeters }
        val lap = route("S>", "L>", "S>", "K>")
        val truth = drive(fork, lap + lap + lap + lap + lap, startAlong = 30.0)
        val noisy = fixes(fork, truth, sigma = 1.5, seed = 3)
        val options = LayoutMatcherOptions(maxHypotheses = 32)
        repeat(5) { LayoutMatcher(fork, options).also { m -> noisy.forEach(m::onFix) } }
        var best = Long.MAX_VALUE
        repeat(10) {
            val matcher = LayoutMatcher(fork, options)
            val start = System.nanoTime()
            noisy.forEach(matcher::onFix)
            best = minOf(best, System.nanoTime() - start)
        }
        val micros = best / 1000.0 / noisy.size
        println(
            "layout matcher: %.2f us per fix (%d fixes, %.0f m of corridors, at most %d hypotheses)"
                .format(micros, noisy.size, lengths, options.maxHypotheses),
        )
        assertTrue(lengths > 3000.0)
        assertTrue(micros < 200.0, "a fix took $micros us")
    }
}
