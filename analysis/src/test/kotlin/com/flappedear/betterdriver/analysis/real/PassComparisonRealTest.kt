@file:Suppress("MagicNumber") // Arek's sessions and what they show.

package com.flappedear.betterdriver.analysis.real

import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.focus.FocusMetric
import com.flappedear.betterdriver.analysis.focus.NextFocus
import com.flappedear.betterdriver.analysis.focus.NoChangeReason
import com.flappedear.betterdriver.analysis.focus.nextSessionPlan
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.analysis.takeaways.TakeawayLesson
import com.flappedear.betterdriver.analysis.takeaways.driveTakeaways
import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.timing.track.Track
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What to change in a corner (FBBD-540) on Arek's real track sessions: Jastrząb 29 Aug and Silesia
 * Ring 27 Sep (RaceChrono, 10 Hz GNSS, the FR-S's brake and accelerator over OBD), with their corners
 * unnamed, as recorded and again with GPS alone (every pedal and accelerometer channel taken away, as
 * a phone or a RaceBox without OBD records). Every next-session focus and every lesson worth a change
 * says either what to change or why nothing can be named; with GPS alone nothing pedal-based is
 * named and a braking point is said without its number.
 */
class PassComparisonRealTest {
    @TempDir
    lateinit var tmp: File

    private fun sessions(files: List<String>, track: Track): List<Pair<String, TelemetrySession>> {
        val store = SessionStore(File(tmp, "sessions"))
        return files.map { name ->
            val id = RealCorpus.import(store, File(tmp, "staging"), name, listOf(track)).id
            name.substringAfter("-2026-").substringBefore("-racechrono") to telemetrySessionOf(store.read(id), track)
        }
    }

    private val all by lazy {
        sessions(RealCorpus.JASTRZAB_DAY, RealCorpus.jastrzabTrack()) +
            sessions(RealCorpus.SILESIA_DAY, RealCorpus.silesiaTrack())
    }

    private fun describe(f: NextFocus) =
        "${f.name} ${f.timeAvailableSeconds?.let { "%.2f s".format(it) }} ${f.confidence.level}: " +
            (f.changes.map { "${it.metric.code} ${"%+.1f".format(it.delta)} ${it.unit}" }.ifEmpty { null }?.toString()
                ?: "none (${f.noChange?.code}, compared ${f.compared.map { it.code }})") + " | ${f.what}"

    @Test
    fun `every focus says what to change or why not`() {
        var focuses = 0
        var named = 0
        for ((name, session) in all) {
            val plan = nextSessionPlan(analyzeSession(session))
            for (f in plan.focuses) {
                println("$name ${describe(f)}")
                focuses++
                if (f.changes.isNotEmpty()) named++
                assertTrue(f.changes.isNotEmpty() || f.noChange != null, "$name ${f.name}")
                if (f.confidence.level != Confidence.LOW) assertTrue(f.what.isNotBlank(), "$name ${f.name}")
            }
        }
        println("focuses $focuses, with a change $named")
        assertTrue(focuses >= 9)
        // Before FBBD-540 most focuses at these tracks named nothing; most name a change now.
        assertTrue(named * 2 > focuses, "$named of $focuses")
    }

    @Test
    fun `with GPS alone no pedal is compared and braking carries no number`() {
        var focuses = 0
        var named = 0
        for ((name, full) in all) {
            val session = gpsOnly(full)
            val analysis = analyzeSession(session)
            for (f in nextSessionPlan(analysis).focuses) {
                println("gps $name ${describe(f)}")
                focuses++
                if (f.changes.isNotEmpty()) named++
                assertTrue(f.changes.isNotEmpty() || f.noChange != null, "$name ${f.name}")
                val metrics = f.changes.map { it.metric } + f.compared
                for (pedal in listOf(FocusMetric.BrakePressure, FocusMetric.ThrottlePickup, FocusMetric.Coasting)) {
                    assertFalse(pedal in metrics, "$name ${f.name} $pedal")
                }
                f.changes.filter { it.metric == FocusMetric.BrakingPoint || it.metric == FocusMetric.BrakeRelease }
                    .forEach { assertFalse(it.precise, "$name ${f.name} ${it.metric}") }
            }
            for (c in driveTakeaways(analysis)?.corners.orEmpty()) {
                if (c.lesson == TakeawayLesson.RepeatBest) assertTrue(c.noChange != null, "$name ${c.name}")
                if (c.lesson == TakeawayLesson.Change) assertTrue(c.changes.isNotEmpty(), "$name ${c.name}")
            }
        }
        println("gps focuses $focuses, with a change $named")
        assertTrue(focuses >= 9)
        assertTrue(named > 0)
    }

    @Test
    fun `takeaway lessons name a change or why there is none`() {
        val lessons = mutableMapOf<TakeawayLesson, Int>()
        val reasons = mutableMapOf<NoChangeReason?, Int>()
        for ((name, session) in all) {
            val takeaways = driveTakeaways(analyzeSession(session)) ?: continue
            for (c in takeaways.corners) {
                lessons.merge(c.lesson, 1, Int::plus)
                println(
                    "$name ${c.name} ${c.lesson} loss ${c.cleanLossSeconds?.let { "%.2f".format(it) }} " +
                        "${c.changes.map { "${it.metric.code} ${"%+.1f".format(it.delta)}" }} ${c.noChange?.code}",
                )
                if (c.lesson == TakeawayLesson.RepeatBest) {
                    reasons.merge(c.noChange, 1, Int::plus)
                    assertTrue(c.noChange != null, "$name ${c.name}")
                }
            }
        }
        println("lessons $lessons, no-change reasons $reasons")
        assertEquals(null, reasons[null])
    }

    /** [session] as GPS alone records it: positions, speed and accuracy, no pedals and no accelerometer. */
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
