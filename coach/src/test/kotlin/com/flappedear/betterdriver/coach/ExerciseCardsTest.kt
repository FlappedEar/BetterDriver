@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.analysis.learning.BrakeToThrottleGaps
import com.flappedear.betterdriver.analysis.learning.GapObservation
import com.flappedear.betterdriver.analysis.learning.SessionLearning
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The learning coach's cards on a session's Summary (FBBD-418 UI-323 B / UI-324 B, FBBD-419 UI-325 A /
 * UI-326 A): the pick only on the track's latest session with proposals, one line each; the result on
 * the session the exercise was driven in, with the question's answers in the card when it is asked.
 */
class ExerciseCardsTest {
    private val line = CornerPick("Corner 9", listOf(50.0, 50.0001), listOf(19.0, 19.0001), "s1", "c9", 2)
    private val learning = SessionLearning(
        BrakeToThrottleGaps(
            observations = listOf(
                GapObservation("c9", "Corner 9", 1.4, 0.2, 0.4, 5, 6, (1..6).toList(), "Observed in Corner 9."),
            ),
        ),
    )

    private fun record(session: String, start: Long, proposals: Boolean = true) = SessionFocusRecord(
        trackId = "sim",
        sessionId = session,
        sessionStartUtcMillis = start,
        exercises = if (proposals) proposals(session) else emptyList(),
    )

    private fun proposals(session: String) = exerciseProposals(session, learning, emptyList(), mapOf("c9" to line))

    @Test
    fun `the pick reads one line each, only on the latest session with proposals`() {
        val s1 = record("s1", 1)
        val cards = exerciseCards("sim", listOf(s1), "s1")!!
        val pick = cards.pick!!
        assertNull(cards.result)
        assertEquals("Corner 9 · Brake to throttle", pick.options.single().title)
        assertEquals("1.4 s → 0.4 s or less off both pedals", pick.options.single().line)
        assertNull(pick.pickedId)
        assertFalse(pick.skipped)
        // A later session with proposals takes the pick over; one without leaves it here.
        assertNull(exerciseCards("sim", listOf(s1, record("s2", 2)), "s1"))
        val noneAfter = listOf(s1, record("s2", 2, proposals = false))
        assertEquals(s1.sessionId, exerciseCards("sim", noneAfter, "s1")?.pick?.sessionId)
        // Picked, or skipped.
        val id = s1.exercises.single().id
        val picked = listOf(s1.copy(exercisePick = ExercisePick(id, 5)))
        assertEquals(id, exerciseCards("sim", picked, "s1")?.pick?.pickedId)
        assertTrue(exerciseCards("sim", listOf(s1.copy(exercisePick = ExercisePick(null, 5))), "s1")!!.pick!!.skipped)
    }

    @Test
    fun `the result shows on the driven session, the question's answers in the card`() {
        val s1 = record("s1", 1)
        val id = s1.exercises.single().id
        val notDone = ExerciseOutcome("s2", id, OutcomeNotDone, text = "Corner 9: 1.3 s off both pedals.", asked = true)
        val history = listOf(s1.copy(exercisePick = ExercisePick(id, 5), exerciseOutcome = notDone), record("s2", 2))
        val result = exerciseCards("sim", history, "s2")!!.result!!
        assertEquals("s1", result.sourceSessionId)
        assertEquals("Exercise · Not done yet", result.heading)
        assertEquals("Corner 9: 1.3 s off both pedals.", result.text)
        assertEquals("Why the gap?", result.question)
        assertEquals(listOf("Traffic", "Car moving", "On purpose", "Not sure"), result.answers.map { it.words })
        assertTrue(result.notDone)
        assertNull(result.answer)
        // s2 also has its own proposals for the next session.
        assertEquals("s2", exerciseCards("sim", history, "s2")!!.pick!!.sessionId)
        // Answered, and a result that asks nothing.
        val answered = history.map { r -> r.copy(exerciseOutcome = r.exerciseOutcome?.copy(answer = AnswerTraffic)) }
        assertEquals(AnswerTraffic, exerciseCards("sim", answered, "s2")!!.result!!.answer)
        val faster = history.map { r ->
            r.copy(exerciseOutcome = r.exerciseOutcome?.copy(outcome = OutcomeDoneFaster, asked = false))
        }
        val f = exerciseCards("sim", faster, "s2")!!.result!!
        assertEquals("Exercise · Done · faster", f.heading)
        assertTrue(f.faster)
        assertNull(f.question)
        assertTrue(f.answers.isEmpty())
        // Not on the session it was picked after.
        assertNull(exerciseCards("sim", history, "s1")?.result)
    }

    @Test
    fun `an answer that explains the gap drops it from the next pick card at once`() {
        val dir = Files.createTempDirectory("answer").toFile()
        try {
            val store = SessionFocusStore(dir.path)
            val s1 = record("s1", 1)
            val id = s1.exercises.single().id
            val notDone = ExerciseOutcome("s2", id, OutcomeNotDone, asked = true)
            store.save(s1.copy(exercisePick = ExercisePick(id, 5), exerciseOutcome = notDone))
            store.save(record("s2", 2))
            assertEquals(1, exerciseCards("sim", store.history("sim"), "s2")!!.pick!!.options.size)
            val answered = answerExercise(store, "sim", "s1", "s2", AnswerOnPurpose)
            assertEquals(AnswerOnPurpose, answered?.exerciseOutcome?.answer)
            // The gap was the only proposal: no pick card is left.
            assertNull(exerciseCards("sim", store.history("sim"), "s2")?.pick)
            assertTrue(store.get("sim", "s2")!!.exercises.isEmpty())
            // A session already picked keeps its proposals as picked.
            store.save(record("s3", 3))
            store.pickExercise("sim", "s3", store.get("sim", "s3")!!.exercises.single().id, 6)
            answerExercise(store, "sim", "s1", "s3", AnswerCarMoving)
            assertEquals(1, store.get("sim", "s3")!!.exercises.size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
