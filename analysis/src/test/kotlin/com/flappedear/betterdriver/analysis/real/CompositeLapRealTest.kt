// Arek's sessions and what they show.
@file:Suppress("MagicNumber", "CyclomaticComplexMethod", "NestedBlockDepth", "LongMethod")

package com.flappedear.betterdriver.analysis.real

import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.compare.compareLaps
import com.flappedear.betterdriver.analysis.compare.compareToComposite
import com.flappedear.betterdriver.analysis.compare.speedByDistance
import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.map.compositeLapMap
import com.flappedear.betterdriver.analysis.map.interpolate
import com.flappedear.betterdriver.analysis.optimal.CompositeLapIndex
import com.flappedear.betterdriver.analysis.optimal.OptimalKind
import com.flappedear.betterdriver.analysis.optimal.compositeSectorTimes
import com.flappedear.betterdriver.analysis.optimal.compositeTrace
import com.flappedear.betterdriver.analysis.optimal.optimalLap
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.timing.track.Track
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A lap against its composite laps (FBBD-544) on Arek's real track sessions with GPS alone (every
 * pedal and accelerometer channel taken away), corners unnamed: Jastrząb 29 Aug and Silesia Ring
 * 27 Sep. Every timed lap compares with the realistic optimal and the raw theoretical best: the
 * delta runs from 0 at the line to the lap time minus the composite's at the finish without a jump
 * at any joint, the composite's segment times add up to it, it has a line on the map, and a channel
 * the session lacks reads as nothing along it.
 */
class CompositeLapRealTest {
    @TempDir
    lateinit var tmp: File

    private fun sessions(files: List<String>, track: Track): List<Pair<String, TelemetrySession>> {
        val store = SessionStore(File(tmp, "sessions"))
        return files.map { name ->
            val id = RealCorpus.import(store, File(tmp, "staging"), name, listOf(track)).id
            name.substringBefore("-racechrono") to gpsOnly(telemetrySessionOf(store.read(id), track))
        }
    }

    @Test
    fun `every lap compares with both composite laps on GPS alone`() {
        val all = sessions(RealCorpus.JASTRZAB_DAY, RealCorpus.jastrzabTrack()) +
            sessions(RealCorpus.SILESIA_DAY, RealCorpus.silesiaTrack())
        var compared = 0
        var finishes = 0
        for ((name, session) in all) {
            val analysis = analyzeSession(session)
            val length = assertNotNull(analysis.axis, name).lengthMeters
            for (kind in OptimalKind.entries) {
                val composite = optimalLap(analysis, kind).lap
                if (composite == null) {
                    println("$name $kind none: ${optimalLap(analysis, kind).why}")
                    continue
                }
                val sectors = assertNotNull(compositeSectorTimes(analysis, kind), "$name $kind")
                assertEquals(composite.totalSeconds, sectors.sumOf { it.seconds }, 1e-6, "$name $kind")
                val trace = compositeTrace(analysis, kind)
                assertTrue(trace.size >= composite.parts.size, "$name $kind runs")
                assertTrue(speedByDistance(session, trace).isNotEmpty(), "$name $kind speed")
                // The brake channel is gone: nothing along the composite, as along a driven lap.
                val samples = trace.flatMap { it.samples }
                assertTrue(samples.all { session.valueAt(Aliases.BRAKE, it.telemetryTime) == null })
                val map = assertNotNull(compositeLapMap(analysis, session, kind), "$name $kind map")
                assertEquals(CompositeLapIndex, map.lapIndex)
                assertEquals(kind, map.lapKind)
                println(
                    "$name $kind ${"%.2f".format(composite.totalSeconds)} s, ${composite.parts.size} parts " +
                        "from laps ${composite.laps}, ${trace.size} runs, ${map.runs.size} map runs",
                )
                for ((index, lap) in analysis.laps.timedLaps.withIndex()) {
                    val what = "$name $kind lap ${lap.number}"
                    val c = assertNotNull(compareToComposite(analysis, session, kind, index), what)
                    assertEquals(kind, c.referenceKind)
                    if (c.delta.isEmpty()) continue
                    compared++
                    val first = c.delta.first().first()
                    // 0 at the line, to within where the lap's first fixes put it (as against a driven lap).
                    if (first.distanceMeters == 0.0) assertEquals(0.0, first.value, 0.2, "$what start")
                    // Against the fastest lap the same lap's own steps are the same: what is left is the
                    // composite's, which over 5 m is never a second, so nothing jumps at a joint.
                    val fastest = analysis.laps.fastestLapIndex?.let { compareLaps(analysis, session, it, index) }
                    for (run in c.delta) for ((a, b) in run.zipWithNext()) {
                        val own = fastest?.let { f ->
                            val x = interpolate(f.delta, a.distanceMeters)
                            val y = interpolate(f.delta, b.distanceMeters)
                            if (x != null && y != null) y - x else null
                        } ?: continue
                        assertTrue(
                            abs((b.value - a.value) - own) < 1.0,
                            "$name $kind lap ${lap.number} at ${a.distanceMeters} m: ${b.value - a.value} vs $own",
                        )
                    }
                    val last = c.delta.last().last()
                    if (last.distanceMeters == length) {
                        finishes++
                        assertEquals(lap.durationSeconds - composite.totalSeconds, last.value, 0.02, what)
                        // Both composites are never slower than the fastest lap.
                        if (index == analysis.laps.fastestLapIndex) assertTrue(last.value >= -1e-6, "$what fastest")
                    }
                }
            }
        }
        println("compared $compared laps, $finishes to the finish")
        assertTrue(compared >= 40, "$compared")
        assertTrue(finishes * 10 >= compared * 8, "$finishes of $compared")
    }

    private fun gpsOnly(session: TelemetrySession): TelemetrySession {
        val dropped = listOf(
            Aliases.BRAKE, Aliases.THROTTLE, Aliases.LONGITUDINAL_ACCELERATION, Aliases.LATERAL_ACCELERATION,
        )
        val gone = dropped.mapNotNull { session.aliases[it] }.toSet() + dropped
        return TelemetrySession(
            channels = session.channels.filterKeys { it !in gone },
            aliases = session.aliases.filterKeys { it !in dropped },
            timingGates = session.timingGates,
            metadata = session.metadata,
        )
    }
}
