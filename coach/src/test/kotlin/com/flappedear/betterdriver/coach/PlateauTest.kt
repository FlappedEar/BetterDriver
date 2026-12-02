@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.RecorderEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The coach keeps coaching once the driver stops improving (FBBD-505). */
class PlateauTest {
    private val sim = SimCircuit()
    private val track = sim.track()
    private val steady = SimCircuit.Pace()

    /**
     * Corner [k] braked 25 m early, then 15 km/h faster through the apex: as fast over the whole
     * corner as [steady] (within [MinLossMicros]), but slower to the apex and faster from it. Driven
     * on alternate laps with [steady], the own target has nothing to ask for; the theoretical best
     * (the steady entry, this exit) does.
     */
    private fun lateApex(k: Int) = SimCircuit.Pace(
        earlierM = List(4) { if (it == k) 25.0 else 0.0 },
        kmh = List(4) { if (it == k) 15.0 else 0.0 },
    )

    /** Corner [k] braked 15 m early on every lap: steady, so the own target asks for nothing. */
    private fun earlyBrake(k: Int) = SimCircuit.Pace(earlierM = List(4) { if (it == k) 15.0 else 0.0 })

    /** A pick of bend [k] as the lap analysis makes it: its line every 5 m from 10 m before it to 10 m after. */
    private fun pick(k: Int): CornerPick {
        val from = sim.apexes[k] - sim.arc / 2 - 10
        val points = (0..((sim.arc + 20) / 5).toInt()).map { sim.frame.toGeo(sim.xy(from + it * 5.0)) }
        return CornerPick("Corner ${k + 1}", points.map { it.lat }, points.map { it.lon }, "s1")
    }

    private fun run(engine: CueEngine, paces: List<SimCircuit.Pace>): List<Cue> =
        sim.drive(paces).fixes.flatMap { engine.update(it).cues }

    private val pass = CornerPass(
        2, 1, brakeAt = 100.0, apexAt = 200.0, entryKmh = 150.0, minKmh = 70.0, timeMicros = 8_000_000,
        apexMicros = 5_000_000, pickupAt = 230.0,
    )

    @Test
    fun `the theoretical best is the entry of one pass and the exit of another`() {
        // a: quick to the apex, slow out; b: slow in, quick out; each driven twice.
        val a = pass.copy(lap = 1, timeMicros = 8_000_000, apexMicros = 5_000_000, brakeAt = 110.0)
        val a2 = a.copy(lap = 3, timeMicros = 8_010_000, apexMicros = 5_010_000)
        val b = pass.copy(lap = 2, timeMicros = 8_000_000, apexMicros = 5_400_000, pickupAt = 215.0)
        val b2 = b.copy(lap = 4, timeMicros = 8_020_000, apexMicros = 5_420_000)
        val ideal = assertNotNull(idealPass(listOf(a, b, a2, b2)))
        // The second best of each half: a2's entry (5.01 s), b2's exit (2.60 s).
        assertEquals(5_010_000L, ideal.apexMicros)
        assertEquals(5_010_000L + 2_600_000L, ideal.timeMicros)
        assertEquals(110.0, ideal.brakeAt, "the entry pass's brake point")
        assertEquals(215.0, ideal.pickupAt, "the exit pass's throttle point")
        assertNull(ideal.steering)
    }

    @Test
    fun `no theoretical best from one pass or when one pass is best at both halves`() {
        assertNull(idealPass(listOf(pass)))
        // Without the time to the apex the halves are not known.
        assertNull(idealPass(listOf(pass.copy(apexMicros = null), pass.copy(lap = 2, apexMicros = null))))
        // The same pass is second best at both halves: no target beyond the own one.
        val slow = pass.copy(lap = 2, timeMicros = 8_100_000, apexMicros = 5_050_000)
        assertNull(idealPass(listOf(pass, slow, pass.copy(lap = 3, timeMicros = 8_200_000, apexMicros = 5_100_000))))
        // A pass too weak to coach from (a long GNSS gap) is no half of a target.
        val gap = pass.copy(lap = 4, gapMicros = 5_000_000)
        assertNull(idealPass(listOf(pass, gap)))
    }

    @Test
    fun `a driver as fast as his own target is coached towards his theoretical best`() {
        val paces = List(14) { if (it % 2 == 0) lateApex(1) else steady }
        val cues = run(CueEngine(track, CoachSettings(Verbosity.Full)), paces).filter { it.kind == CueKind.Corner }
        assertTrue(cues.isNotEmpty(), "no corner cue on a plateau")
        for (cue in cues) {
            assertEquals(2, cue.corner)
            assertEquals(TargetSource.Ideal, cue.source, cue.text)
            assertIs<Advice.BrakeLater>(cue.advice, cue.text)
        }
        // Not before the own target gave nothing on PlateauLaps of its laps: learning laps 2 to 4 and laps 5 to 6.
        assertTrue(cues.first().lap > 6, "first cue on lap ${cues.first().lap}")
        // Logged with its source and read back.
        val read = assertNotNull(CoachEvents.parseCue(0, CoachEvents.cueText(cues.first())))
        assertEquals(TargetSource.Ideal, read.source)
        assertTrue(" src=ideal " in CoachEvents.cueText(cues.first()))
    }

    @Test
    fun `without a plateau nothing changes`() {
        // The same corner, steady on every lap: no theoretical best beyond the own target, no cue.
        val cues = run(CueEngine(track, CoachSettings(Verbosity.Full)), List(12) { steady })
        assertEquals(emptyList(), cues.filter { it.kind == CueKind.Corner }.map { it.text })
        // An own cue is still logged without a source.
        val own = Cue(1, 0, 5, CueKind.Corner, "Turn 2, brake later", 2, Advice.BrakeLater(10))
        assertTrue(" src=" !in CoachEvents.cueText(own))
        assertNull(assertNotNull(CoachEvents.parseCue(0, CoachEvents.cueText(own))).source)
    }

    @Test
    fun `a faster driver's lap is the target when his own laps give none`() {
        val rival = tracedLaps(track, sim.drive(List(2) { steady }).fixes.asSequence())
            .first { it.lap.countsForBest }
        val paces = List(12) { earlyBrake(1) }
        val alone = run(CueEngine(track, CoachSettings(Verbosity.Full)), paces).filter { it.kind == CueKind.Corner }
        assertEquals(emptyList(), alone.map { it.text }, "steady laps alone give nothing")
        val cues = run(CueEngine(track, CoachSettings(Verbosity.Full), rival = rival), paces)
            .filter { it.kind == CueKind.Corner }
        assertTrue(cues.isNotEmpty(), "no cue towards the rival")
        for (cue in cues) {
            assertEquals(2, cue.corner)
            assertEquals(TargetSource.Rival, cue.source, cue.text)
            val advice = assertIs<Advice.BrakeLater>(cue.advice, cue.text)
            assertTrue(advice.meters <= MaxBrakeLaterMeters, "capped: ${advice.meters}")
        }
        val read = assertNotNull(CoachEvents.parseCue(0, CoachEvents.cueText(cues.first())))
        assertEquals(TargetSource.Rival, read.source)
        // A rival slower through the corner than the driver's own target is no target there.
        val slower = tracedLaps(track, sim.drive(List(2) { earlyBrake(1).copy(earlierM = listOf(0.0, 40.0, 0.0, 0.0)) })
            .fixes.asSequence()).first { it.lap.countsForBest }
        val none = run(CueEngine(track, CoachSettings(Verbosity.Full), rival = slower), paces)
        assertEquals(emptyList(), none.filter { it.kind == CueKind.Corner }.map { it.text })
    }

    @Test
    fun `focus corners with nothing to say make way for one with time to find said once`() {
        // The session focus is corners 1 to 3, driven steady; corner 4 has time to find against its theoretical best.
        val focus = (0..2).map(::pick)
        val paces = List(18) { if (it % 2 == 0) lateApex(3) else steady }
        val cues = run(CueEngine(track, CoachSettings(Verbosity.Focus), focus = focus), paces)
        val refocus = cues.filter { it.kind == CueKind.Refocus }
        assertEquals(listOf("Now, Turn 4"), refocus.map { it.text })
        assertEquals(listOf(4), refocus.single().turns)
        val corner = cues.filter { it.kind == CueKind.Corner }
        assertTrue(corner.isNotEmpty(), "no cue at the corner that came in")
        val came = refocus.single().lap
        assertTrue(corner.all { it.corner == 4 && it.lap >= came }, corner.map { "${it.lap} ${it.text}" }.toString())
        // Without it the session focus stays on the steady corners and says nothing about corners.
        val before = run(CueEngine(track, CoachSettings(Verbosity.Focus), focus = focus), List(18) { steady })
        val said = before.filter { it.kind == CueKind.Corner || it.kind == CueKind.Refocus }
        assertEquals(emptyList(), said.map { it.text })
    }

    @Test
    fun `the drive log says when the focus moved`() {
        val focus = (0..2).map(::pick)
        val session = CoachSession(CoachSettings(Verbosity.Focus), track, null, focus = focus)
        val paces = List(18) { if (it % 2 == 0) lateApex(3) else steady }
        val events = sim.drive(paces).fixes.flatMap { f -> session.onFix(f, f.tMicros) { true }.events }
        val moved = events.filter { it.kind == CoachEvents.FOCUS_MOVED }
        assertTrue(moved.isNotEmpty(), "no focus move logged")
        val first = moved.first().text
        assertTrue(first.matches(Regex("lap=\\d+ rested=[1-3](,[1-3])* came=4")), first)
    }

    @Test
    fun `with an exercise the focus never moves`() {
        val corner1 = pick(0)
        val exercise = ExerciseProposal(
            "s1/focus/c1", ExerciseFocus, segmentId = "c1", where = "Corner 1", seen = "", practise = "", better = "",
            baseline = ExerciseBaseline("test"), lats = corner1.lats, lons = corner1.lons,
        )
        val paces = List(18) { if (it % 2 == 0) lateApex(3) else steady }
        val engine = CueEngine(track, CoachSettings(Verbosity.Focus), focus = listOf(corner1), exercise = exercise)
        val cues = run(engine, paces)
        assertEquals(emptyList(), cues.filter { it.kind == CueKind.Refocus }.map { it.text })
        assertTrue(cues.none { it.kind == CueKind.Corner && it.corner == 4 })
    }

    @Test
    fun `the moved focus is said and shown in both languages and is no corner cue to review`() {
        assertEquals("Now, Turn 8", Phrases.refocus(listOf(8)))
        assertEquals("Now, turns 8 and 3", Phrases.refocus(listOf(8, 3)))
        assertEquals("Teraz, Ósemka", PolishPhrases.refocus(listOf(8)))
        assertEquals("Now: T8 · T3", Phrases.refocusLine(listOf(8, 3)))
        assertEquals("Teraz: T8", PolishPhrases.refocusLine(listOf(8)))
        for (book in listOf<PhraseBook>(Phrases, PolishPhrases)) {
            assertTrue(CueClips.covers(book.refocus(listOf(8)), book), "clips for ${book.refocus(listOf(8))}")
        }
        val cue = Cue(3, 1_000, 6, CueKind.Refocus, "Now, Turn 8", turns = listOf(8))
        val read = assertNotNull(CoachEvents.parseCue(1_000, CoachEvents.cueText(cue)))
        assertEquals(CueKind.Refocus, read.kind)
        assertEquals(listOf(8), read.turns)
        assertEquals("Now: T8", CoachLines(Phrases).cue(read, null, null).text)
        val review = CueReview.of(listOf(RecorderEvent(1_000, CoachEvents.CUE, CoachEvents.cueText(cue))))
        assertTrue(review.cues.isEmpty())
    }
}
