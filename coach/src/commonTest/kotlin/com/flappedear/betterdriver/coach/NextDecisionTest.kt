@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the engine says on the next occasion after a cue (FBBD-532), driven end to end on the simulated
 * circuit: turn 2 braked early gets "brake later"; the driver then brakes as early, but carries more
 * speed and beats the target.
 */
class NextDecisionTest {
    private val sim = SimCircuit()
    private val track = sim.track()

    private fun turn2(earlier: Double, kmh: Double = 0.0) =
        SimCircuit.Pace(earlierM = listOf(0.0, earlier, 0.0, 0.0), kmh = listOf(0.0, kmh, 0.0, 0.0))

    private val early = turn2(30.0)

    /** On the brake as early, 25 km/h more through the apex: quicker than the target. */
    private val ownWay = turn2(45.0, 25.0)

    private class Run(val cues: List<Cue>, val results: List<CueResult>) {
        val corner get() = cues.filter { it.kind == CueKind.Corner }
    }

    /** Three learning laps and the cued lap braked [early], as [tried]; then [paces]. */
    private fun drive(tried: SimCircuit.Pace, vararg paces: SimCircuit.Pace): Run {
        val steady = sim.drive(List(3) { SimCircuit.Pace() }).fixes.asSequence()
        val reference = assertNotNull(buildReference(track, listOf(SessionLaps("earlier", tracedLaps(track, steady)))))
        val engine = CueEngine(track, CoachSettings(Verbosity.Full), reference)
        val updates = sim.drive(listOf(early, early, early, tried) + paces).fixes.map(engine::update)
        return Run(updates.flatMap { it.cues }, updates.flatMap { it.results })
    }

    private fun Run.text() = cues.map { "${it.lap} ${it.text}" } +
        results.map { "${it.after.lap} improved=${it.improved} ${it.gainMicros} ${it.after} target=${it.cue.target}" }

    @Test
    fun adviceTheDriverSolvedHisOwnWayIsNotSaidAgain() {
        // Lap 6 is driven the same way but slower, by more than the usual spread: not by the brake point.
        val run = drive(ownWay, turn2(42.0, 8.0), ownWay)
        val first = run.corner.first()
        assertIs<Advice.BrakeLater>(first.advice, run.text().toString())
        val tried = run.results.first()
        assertEquals(false, tried.improved)
        assertTrue(tried.after.timeMicros <= tried.cue.target!!.timeMicros - MinLossMicros, run.text().toString())
        assertTrue(run.corner.drop(1).none { it.advice is Advice.BrakeLater }, run.text().toString())
        // The quick pass is praised once, as the driver's own way: not "that worked", nor "best yet" on top.
        assertEquals(
            listOf(5 to Praise.OwnWay),
            run.cues.filter { it.kind == CueKind.Praise && it.lap == 5 }.map { it.lap to it.praise },
        )
    }

    @Test
    fun theProblemBackIsAskedForAgain() {
        // Lap 6 brakes as early as before the cue and is as slow at the apex: the old problem.
        val run = drive(ownWay, turn2(60.0), ownWay)
        assertEquals(listOf(5, 7), run.corner.filter { it.advice is Advice.BrakeLater }.map { it.lap }, "${run.text()}")
    }

    @Test
    fun anotherProblemInTheSameCornerIsStillCoached() {
        // Lap 6 brakes as on the quick lap but is slow at the apex: the corner is not muted.
        val run = drive(ownWay, turn2(30.0, -8.0), ownWay)
        val next = run.corner.single { it.lap == 7 }
        assertTrue(next.asked.any { it is Advice.CarrySpeed }, run.text().toString())
    }
}
