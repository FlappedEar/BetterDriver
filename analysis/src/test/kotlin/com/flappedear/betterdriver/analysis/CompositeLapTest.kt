@file:Suppress("MagicNumber", "ComplexCondition") // Hand-made laps and what they add up to.

package com.flappedear.betterdriver.analysis

import com.flappedear.betterdriver.analysis.compare.ChartPoint
import com.flappedear.betterdriver.analysis.compare.compareToComposite
import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.laps.LapSession
import com.flappedear.betterdriver.analysis.laps.LapSessionStatus
import com.flappedear.betterdriver.analysis.laps.TimedLap
import com.flappedear.betterdriver.analysis.map.interpolate
import com.flappedear.betterdriver.analysis.optimal.CompositeLapIndex
import com.flappedear.betterdriver.analysis.optimal.JointThresholds
import com.flappedear.betterdriver.analysis.optimal.OptimalKind
import com.flappedear.betterdriver.analysis.optimal.OptimalLapUnavailable
import com.flappedear.betterdriver.analysis.optimal.RealisticOptimalLap
import com.flappedear.betterdriver.analysis.optimal.RealisticSector
import com.flappedear.betterdriver.analysis.optimal.compositeSectorTimes
import com.flappedear.betterdriver.analysis.optimal.compositeTrace
import com.flappedear.betterdriver.analysis.optimal.optimalLap
import com.flappedear.betterdriver.analysis.progress.ProgressAxis
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.ProjectedSample
import com.flappedear.betterdriver.analysis.segments.ApprovedSegments
import com.flappedear.betterdriver.analysis.segments.LapSectorTimes
import com.flappedear.betterdriver.analysis.segments.SectorTime
import com.flappedear.betterdriver.analysis.segments.TheoreticalBestLap
import com.flappedear.betterdriver.analysis.segments.TheoreticalBestSector
import com.flappedear.betterdriver.analysis.segments.TrackSegment
import com.flappedear.betterdriver.analysis.segments.TrackSegmentType
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Comparing a lap with a composite lap (FBBD-544) on a hand-made 1,000 m lap: segment A (100-300 m),
 * corner B (300-600 m) and C (600-100 m, over the start/finish line). Each lap drives every segment
 * at an even pace; a lap's speed channel is 10 times its number, so a sample tells which lap it is from.
 */
class CompositeLapTest {
    private val length = 1_000.0
    private val segments = ApprovedSegments(
        listOf(
            TrackSegment("a", "A", TrackSegmentType.Straight, 100.0, 300.0),
            TrackSegment("b", "B", TrackSegmentType.Corner, 300.0, 600.0),
            TrackSegment("c", "C", TrackSegmentType.Straight, 600.0, 100.0),
        ),
        revision = "test",
    )

    /** A lap from [start] that drives 0-100, A, B and 600-1,000 m in these seconds. */
    private class Plan(
        val number: Int,
        val start: Double,
        val head: Double,
        val a: Double,
        val b: Double,
        val tail: Double,
    ) {
        val marks = listOf(0.0, 100.0, 300.0, 600.0, 1_000.0)
        val times = listOf(0.0, head, head + a, head + a + b, head + a + b + tail).map { start + it }
        val end get() = times.last()
        fun timeAt(meters: Double): Double {
            val i = (1 until marks.size).first { meters <= marks[it] }
            val share = (meters - marks[i - 1]) / (marks[i] - marks[i - 1])
            return times[i - 1] + share * (times[i] - times[i - 1])
        }
    }

    // Lap 1: 6 + 20 + 22 + 12 = 60 s, the fastest. Lap 2: 5 + 19 + 23 + 14 = 61 s. Lap 3: 7 + 21 + 21 + 13 = 62 s.
    private val plans = listOf(
        Plan(1, 10.0, 6.0, 20.0, 22.0, 12.0),
        Plan(2, 70.0, 5.0, 19.0, 23.0, 14.0),
        Plan(3, 131.0, 7.0, 21.0, 21.0, 13.0),
    )

    /** A projection every 10 m; [gapFrom] to [gapTo] metres missing (a GPS gap). */
    private fun trace(p: Plan, gapFrom: Double? = null, gapTo: Double? = null): List<ProgressSegment> {
        val runs = mutableListOf(ProgressSegment())
        for (i in 0..100) {
            val m = i * 10.0
            if (gapFrom != null && gapTo != null && m > gapFrom && m < gapTo) {
                if (runs.last().samples.isNotEmpty()) runs += ProgressSegment()
                continue
            }
            runs.last().samples += ProjectedSample(p.timeAt(m), m, true)
        }
        return runs.filter { it.samples.isNotEmpty() }
    }

    private fun sectorTimes(p: Plan) = LapSectorTimes(
        p.number,
        sectors = segments.segments.map { s ->
            val start = p.timeAt(s.startProgressMeters)
            val end = p.timeAt(s.endProgressMeters)
            val overTheLine = s.endProgressMeters < s.startProgressMeters
            val seconds = if (overTheLine) (p.end - start) + (end - p.start) else end - start
            SectorTime(
                s.id, s.name, s.type, s.startProgressMeters, s.endProgressMeters,
                startTime = start, endTime = end, seconds = seconds,
            )
        },
        valid = true,
    )

    private fun seconds(p: Plan, id: String) = assertNotNull(sectorTimes(p).sector(id)?.seconds)

    private val speed = TelemetrySession(
        mapOf(
            Aliases.SPEED to TelemetryChannel(
                Aliases.SPEED,
                DoubleArray(400) { it * 0.5 },
                DoubleArray(400) { i -> 10.0 * (plans.lastOrNull { it.start <= i * 0.5 }?.number ?: 0) },
            ),
        ),
        emptyMap(),
    )

    // Raw theoretical best: A from lap 2 (19 s), B from lap 3 (21 s), C from lap 1 (6 + 12 = 18 s): 58 s.
    // Realistic optimal: A and C from lap 1, B from lap 3: 6 + 20 + 21 + 12 = 59 s.
    private fun analysis(traces: List<List<ProgressSegment>> = plans.map { trace(it) }) = SessionAnalysis(
        LapSession(
            LapSessionStatus.Available,
            timedLaps = plans.map { TimedLap(it.number, it.start, it.end, it.end - it.start) },
            fastestLapIndex = 0,
        ),
        segments = segments,
        axis = ProgressAxis(lengthMeters = length, valid = true),
        lapTimes = plans.map { sectorTimes(it) },
        traces = traces,
        theoreticalBest = TheoreticalBestLap(
            sectors = listOf(
                TheoreticalBestSector("a", "A", TrackSegmentType.Straight, 19.0, 2),
                TheoreticalBestSector("b", "B", TrackSegmentType.Corner, 21.0, 3),
                TheoreticalBestSector("c", "C", TrackSegmentType.Straight, 18.0, 1),
            ),
            totalSeconds = 58.0,
            valid = true,
        ),
        realisticOptimal = RealisticOptimalLap(
            listOf(
                RealisticSector("a", "A", 1, 20.0),
                RealisticSector("b", "B", 3, 21.0),
                RealisticSector("c", "C", 1, 18.0),
            ),
            emptyList(),
            59.0,
            JointThresholds(),
        ),
    )

    private fun at(runs: List<List<ChartPoint>>, meters: Double) = assertNotNull(interpolate(runs, meters), "$meters m")

    @Test
    fun `the delta to the raw theoretical best adds up part by part`() {
        // Lap 2 (index 1) against A from lap 2, B from lap 3, C from lap 1.
        val c = assertNotNull(compareToComposite(analysis(), speed, OptimalKind.RawTheoreticalBest, 1))
        assertEquals(CompositeLapIndex, c.referenceIndex)
        assertEquals(OptimalKind.RawTheoreticalBest, c.referenceKind)
        assertEquals(1, c.otherIndex)
        assertEquals(1, c.delta.size, "one run, continuous across every joint")
        assertEquals(0.0, at(c.delta, 0.0), 1e-9)
        // C after the line is lap 1's (6 s); lap 2 takes 5 s.
        assertEquals(-1.0, at(c.delta, 100.0), 1e-9)
        // A is lap 2's own: nothing changes over it.
        assertEquals(-1.0, at(c.delta, 200.0), 1e-9)
        assertEquals(-1.0, at(c.delta, 300.0), 1e-9)
        // B: lap 2 takes 23 s, lap 3 21 s.
        assertEquals(0.0, at(c.delta, 450.0), 1e-9)
        assertEquals(1.0, at(c.delta, 600.0), 1e-9)
        // C before the line: lap 2 takes 14 s, lap 1 12 s; at the finish the lap times differ by 61 - 58.
        assertEquals(3.0, at(c.delta, length), 1e-9)
        val lap2 = seconds(plans[1], "a") + seconds(plans[1], "b") + seconds(plans[1], "c")
        assertEquals(lap2 - 58.0, at(c.delta, length), 1e-9)
    }

    @Test
    fun `the reference speed and trace come from each part's own lap`() {
        val a = analysis()
        val c = assertNotNull(compareToComposite(a, speed, OptimalKind.RawTheoreticalBest, 1))
        assertEquals(10.0, at(c.referenceSpeed, 50.0), 1e-9)
        assertEquals(20.0, at(c.referenceSpeed, 200.0), 1e-9)
        assertEquals(30.0, at(c.referenceSpeed, 450.0), 1e-9)
        assertEquals(10.0, at(c.referenceSpeed, 800.0), 1e-9)
        assertEquals(20.0, at(c.otherSpeed, 450.0), 1e-9)

        val trace = compositeTrace(a, OptimalKind.RawTheoreticalBest)
        // C after the line, A, B, C before the line: a run each.
        assertEquals(4, trace.size)
        assertEquals(listOf(0.0, 100.0, 300.0, 600.0), trace.map { it.samples.first().progressMeters })
        assertEquals(listOf(100.0, 300.0, 600.0, length), trace.map { it.samples.last().progressMeters })
        // Each sample keeps its own lap's telemetry time: B is lap 3's.
        assertEquals(plans[2].timeAt(300.0), trace[2].samples.first().telemetryTime, 1e-9)
        assertEquals(plans[0].end, trace[3].samples.last().telemetryTime, 1e-9)
        for (run in trace) assertTrue(run.samples.zipWithNext().all { (x, y) -> y.progressMeters >= x.progressMeters })
    }

    @Test
    fun `the realistic optimal is compared the same way`() {
        val a = analysis()
        // Lap 1 (index 0) against itself except B, which lap 3 drove 1 s quicker.
        val c = assertNotNull(compareToComposite(a, speed, OptimalKind.RealisticOptimal, 0))
        assertEquals(OptimalKind.RealisticOptimal, c.referenceKind)
        assertEquals(0.0, at(c.delta, 300.0), 1e-9)
        assertEquals(1.0, at(c.delta, 600.0), 1e-9)
        assertEquals(1.0, at(c.delta, length), 1e-9)
    }

    @Test
    fun `composite sector times come by segment from the composite`() {
        val raw = assertNotNull(compositeSectorTimes(analysis(), OptimalKind.RawTheoreticalBest))
        assertEquals(listOf("a", "b", "c"), raw.map { it.segmentId })
        assertEquals(listOf(19.0, 21.0, 18.0), raw.map { it.seconds })
        assertEquals(listOf(2, 3, 1), raw.map { it.lapNumber })
        assertEquals(listOf(false, true, false), raw.map { it.corner })
        val realistic = assertNotNull(compositeSectorTimes(analysis(), OptimalKind.RealisticOptimal))
        assertEquals(listOf(20.0, 21.0, 18.0), realistic.map { it.seconds })
        assertEquals(listOf(1, 3, 1), realistic.map { it.lapNumber })
        assertEquals(59.0, realistic.sumOf { it.seconds }, 1e-9)
    }

    @Test
    fun `a GPS gap inside a part starts a new run and is never bridged`() {
        val traces = plans.map { trace(it) }.toMutableList()
        // Lap 3, whose B the raw theoretical best takes, lost GPS from 400 to 500 m.
        traces[2] = trace(plans[2], 400.0, 500.0)
        val a = analysis(traces)
        val trace = compositeTrace(a, OptimalKind.RawTheoreticalBest)
        assertEquals(5, trace.size)
        assertTrue(trace.flatMap { it.samples }.none { it.progressMeters > 400.0 && it.progressMeters < 500.0 })
        val c = assertNotNull(compareToComposite(a, speed, OptimalKind.RawTheoreticalBest, 1))
        assertNull(interpolate(c.delta, 450.0))
        assertEquals(2, c.delta.size)
        assertEquals(3.0, at(c.delta, length), 1e-9)
    }

    @Test
    fun `no composite gives no comparison and says why`() {
        val a = analysis().copy(realisticOptimal = null)
        assertNull(compareToComposite(a, speed, OptimalKind.RealisticOptimal, 0))
        assertTrue(compositeTrace(a, OptimalKind.RealisticOptimal).isEmpty())
        assertNull(compositeSectorTimes(a, OptimalKind.RealisticOptimal))
        assertEquals(OptimalLapUnavailable.NoCompatibleChain, optimalLap(a, OptimalKind.RealisticOptimal).why)
        // The raw theoretical best of the same session is still there.
        assertNotNull(compareToComposite(a, speed, OptimalKind.RawTheoreticalBest, 0))
    }
}
