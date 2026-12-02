@file:Suppress("MagicNumber") // Arek's laps and what they show.

package com.flappedear.betterdriver.analysis.real

import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.laps.deriveSourceLapSession
import com.flappedear.betterdriver.analysis.line.ChainLink
import com.flappedear.betterdriver.analysis.line.ChainRole
import com.flappedear.betterdriver.analysis.line.ExitChain
import com.flappedear.betterdriver.analysis.line.LineSession
import com.flappedear.betterdriver.analysis.line.analyzeDay
import com.flappedear.betterdriver.analysis.line.analyzeLine
import com.flappedear.betterdriver.analysis.line.dayPlan
import com.flappedear.betterdriver.analysis.line.exitChains
import com.flappedear.betterdriver.analysis.line.linePlan
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.feature.analysis.lineUi
import com.flappedear.betterdriver.recorder.store.SessionStore
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The chain of a slow exit (FBBD-518) on Arek's six Jastrząb sessions of 29 Aug 2026 (FR-S, OBD
 * throttle and engine speed, no steering): where each corner's loss starts, his fastest lap of the
 * day and the day's typical lap against the target pass (the second fastest, driven twice).
 */
class ExitChainRealTest {
    @TempDir
    lateinit var tmp: File

    private val track = RealCorpus.jastrzabTrack()

    private fun sessions(): List<LineSession> {
        val store = SessionStore(File(tmp, "sessions"))
        return RealCorpus.JASTRZAB_DAY.map { name ->
            val id = RealCorpus.import(store, File(tmp, "staging"), name, listOf(track)).id
            val s = telemetrySessionOf(store.read(id), track)
            val label = name.substringAfter("2026-08-29-").take(4)
            LineSession(s, deriveSourceLapSession(s), label, "s$label")
        }
    }

    private fun List<ExitChain>.named(n: Int) = single { it.name == "Corner $n" }

    @Test
    fun `the best lap's two corners with time to find both start at the slowest point`() {
        val all = sessions()
        val own = all.single { it.label == "1606" }
        val analysis = analyzeSession(own.session)
        val line = assertNotNull(analyzeLine(analysis, own.session, all.filter { it.label != "1606" }))
        val plan = linePlan(line, assertNotNull(analysis.axis).origin, track.id, "1606", 0L, null)
        // The engine speed gives the gear at the slowest point where the adapter had it.
        assertTrue(plan.corners.count { it.reference.apexGear != null } >= 6)
        val chains = exitChains(plan)
        assertEquals(listOf("Corner 11", "Corner 1"), chains.map { it.name })
        chains.forEach { assertEquals(ChainLink.Apex, it.origin, it.name) }
    }

    @Test
    fun `the session's typical lap shows the chain in the Map tab's corner cards`() {
        val all = sessions()
        val own = all.single { it.label == "1606" }
        val analysis = analyzeSession(own.session)
        val line = assertNotNull(analyzeLine(analysis, own.session, all.filter { it.label != "1606" }))
        val plan = linePlan(line, assertNotNull(analysis.axis).origin, track.id, "s1606", 0L, null)
        val ui = assertNotNull(lineUi(plan, "s1606"))
        val chains = ui.corners.filter { it.chain != null }.associate { it.tag to it.chain!! }
        assertTrue(chains.size >= 6, "${chains.keys}")
        // T8: the throttle no later and still slower out, so the card says it is not the pedals.
        val t8 = assertNotNull(chains["T8"])
        assertEquals(ChainRole.Origin, t8.steps.single { it.title == "Corner exit" }.role)
        assertTrue(t8.note!!.contains("not the pedals"))
        // T2: slower and later at the slowest point, so later on the throttle and slower out.
        val t2 = assertNotNull(chains["T2"])
        assertEquals(ChainRole.Origin, t2.steps.single { it.title == "Slowest point" }.role)
        assertEquals("21 m later", t2.steps.single { it.title == "Throttle" }.value)
        assertEquals(ChainRole.Follows, t2.steps.single { it.title == "Throttle" }.role)
        // Both speeds for the chart, and stretches only where they add up to the corner's time.
        chains.values.forEach { ch ->
            assertTrue(ch.speeds.yours.size > 10 && ch.speeds.target.size > 10)
            if (ch.stretches.isNotEmpty()) assertEquals(ch.gainSeconds, ch.stretches.sumOf { it.seconds }, 0.01)
        }
    }

    @Test
    fun `the day's typical lap loses its exits at the braking, the slowest point or beyond the pedals`() {
        val day = assertNotNull(analyzeDay(sessions()))
        val plan = dayPlan(day, track.id, "2026-08-29", "s1720", 0L).plan
        val chains = exitChains(plan)
        assertTrue(chains.size >= 8, "${chains.size}")
        assertEquals(2.8, chains.sumOf { it.gainSeconds }, 0.15)

        // T3: 14 m earlier on the brakes, 4 km/h slower at the slowest point and out of the corner.
        val t3 = chains.named(3)
        assertEquals(ChainLink.Brake, t3.origin)
        assertEquals(ChainRole.Follows, t3.step(ChainLink.Apex)!!.role)
        assertEquals(ChainRole.Follows, t3.step(ChainLink.Exit)!!.role)
        assertTrue(t3.step(ChainLink.Exit)!!.kmh!! < -3.0)

        // T7: slower and later at the slowest point, so later on the throttle and slower out.
        val t7 = chains.named(7)
        assertEquals(ChainLink.Apex, t7.origin)
        assertEquals(ChainRole.Follows, t7.step(ChainLink.Throttle)!!.role)

        // T5: on the throttle earlier than the target and still slower out: not the pedals.
        val t5 = chains.named(5)
        assertEquals(ChainLink.Exit, t5.origin)
        assertTrue(t5.step(ChainLink.Throttle)!!.meters!! < -10.0)

        // T6: braking 24 m early costs it all; the exit is as fast as the target's.
        val t6 = chains.named(6)
        assertEquals(ChainLink.Brake, t6.origin)
        assertTrue(!t6.slowExit)

        // Every chain with a slower exit names where it starts.
        chains.filter { it.slowExit }.forEach { assertTrue(it.origin != null, it.name) }
    }
}
