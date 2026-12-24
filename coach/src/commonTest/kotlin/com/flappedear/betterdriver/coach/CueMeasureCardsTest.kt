@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.recorder.RecorderEvent
import com.flappedear.betterdriver.timing.gear.GearPull
import com.flappedear.betterdriver.timing.gear.Gearbox
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The review measures a cue by what it asked for: the gear, the way back to the throttle (FBBD-556). */
class CueMeasureCardsTest {
    private val corner = Corner(2, 480.0, 560.0, 152.0, 86.4, Turn.Right)

    /** 24 m/s at 4800 rpm: third in [box]. */
    private val before = CornerPass(2, 4, 480.0, 560.0, 152.0, 86.4, 8_800_000, pickupAt = 584.0, apexRpm = 4800.0)
    private val after = before.copy(lap = 5, timeMicros = 9_000_000, pickupAt = 573.0, apexRpm = 6960.0)
    private val box = Gearbox("probe", listOf(GearPull(2, 290.0, emptyList()), GearPull(3, 200.0, emptyList())), 7450.0)

    @Suppress("LongParameterList") // Each test names only what differs.
    private fun review(
        advice: Advice,
        pass: CornerPass = after,
        also: Advice? = null,
        polish: Boolean = false,
        old: Boolean = false,
        confidence: Confidence = Confidence.HIGH,
        pickupVerdict: Boolean = false,
    ): CueReview {
        val cue = Cue(
            5, 120_000_000L, 5, CueKind.Corner, "Test", 2, advice, before, also = also,
            language = if (polish) CoachLanguage.Polish else CoachLanguage.English,
        )
        val result = CueResult(
            133_000_000L, cue, pass, improved(cue, before, pass, box), before.timeMicros - pass.timeMicros, confidence,
            outcome = outcomeOf(cue, before, pass, corner, confidence, box).takeUnless { old },
        )
        val logged = CoachEvents.resultText(result)
        val text = if (pickupVerdict) {
            // The intermediate log format kept a move based on pickup distance and the actual gear.
            val verdict = if (result.improved) Move.Done else Move.NotDone
            logged.replace(" move=${assertNotNull(result.outcome).move.code}", " move=${verdict.code}").also {
                assertEquals(verdict, CoachEvents.parseResult(it)?.move)
            }
        } else {
            logged
        }
        return CueReview.of(
            listOf(
                RecorderEvent(cue.tMicros, CoachEvents.CUE, CoachEvents.cueText(cue)),
                RecorderEvent(result.tMicros, CoachEvents.RESULT, text),
            ),
        )
    }

    private fun CueReview.said(): Pair<String, String?> = cues.single().card().let { it.verdict to it.outcome }

    @Test
    fun gearCardDescribesGear() {
        assertEquals("Done" to "In second gear, third before", review(Advice.Gear(2)).said())
        assertEquals("Zrobione" to "Na dwójce, poprzednio na trójce", review(Advice.Gear(2), polish = true).said())
        val third = after.copy(apexRpm = 4800.0)
        assertEquals("Not done" to "In third gear, as before", review(Advice.Gear(2), third).said())
        val pl = review(Advice.Gear(2), third, polish = true)
        assertEquals("Nie zrobione" to "Na trójce, jak poprzednio", pl.said())
    }

    @Test
    fun aGearNotKnownIsNoDataAndNoFailure() {
        // No engine speed, and one that fits no gear (a shift).
        for (rpm in listOf(null, 5_700.0)) {
            val unknown = review(Advice.Gear(2), after.copy(apexRpm = rpm))
            assertEquals("No data" to "Gear: no data", unknown.said(), "rpm $rpm")
            assertEquals(0, unknown.judged)
            assertFalse("done" in unknown.summary, unknown.summary)
            val pl = review(Advice.Gear(2), after.copy(apexRpm = rpm), polish = true)
            assertEquals("Brak danych" to "Bieg: brak danych", pl.said())
        }
    }

    @Test
    fun anOldSessionSaysOnlyWhatItLoggedOfTheGear() {
        assertEquals("Done" to "In second gear or lower", review(Advice.Gear(2), old = true).said())
        val pl = review(Advice.Gear(2), polish = true, old = true)
        assertEquals("Zrobione" to "Na dwójce lub niższym biegu", pl.said())
        // Not improved: another gear, or none read. The log does not say which.
        val third = review(Advice.Gear(2), after.copy(apexRpm = 4800.0), old = true)
        assertEquals("No data" to "Gear: no data", third.said())
        assertEquals(0, third.judged)
    }

    /** The throttle back earlier is said in metres; the time between the pedals, what was asked, is not known. */
    @Test
    fun exerciseCardDescribesThrottlePickup() {
        val ask = Advice.BrakeToThrottle()
        val passes = listOf(
            after to ("11 m earlier than before" to "11 m wcześniej niż poprzednio"),
            after.copy(pickupAt = 590.0) to ("6 m later than before" to "6 m później niż poprzednio"),
            after.copy(pickupAt = 584.0) to
                ("at the same point as before" to "w tym samym miejscu co poprzednio"),
        )
        for ((pass, words) in passes) {
            val en = "Back on throttle ${words.first}, time between the pedals not measured"
            val pl = "Powrót na gaz ${words.second}, czas między pedałami niezmierzony"
            for (old in listOf(false, true)) {
                val card = review(ask, pass, old = old)
                assertEquals("No data" to en, card.said())
                assertEquals("Brak danych" to pl, review(ask, pass, polish = true, old = old).said())
                assertEquals(0, card.judged)
                assertFalse("done" in card.summary, card.summary)
            }
        }
        // Not measured well enough for a number.
        val vague = review(ask, confidence = Confidence.MEDIUM).said().second.orEmpty()
        assertTrue(vague.startsWith("Back on throttle earlier than before"), vague)
    }

    @Test
    fun aStoredPickupVerdictCannotProveThePedalGap() {
        val ask = Advice.BrakeToThrottle()
        val unchanged = after.copy(pickupAt = before.pickupAt)
        for (pass in listOf(after, unchanged)) {
            val r = review(ask, pass, pickupVerdict = true)
            assertEquals(if (pass == after) Move.Done else Move.NotDone, r.cues.single().result?.move)
            assertEquals("No data", r.said().first)
            assertEquals(0, r.judged)
            assertEquals(0, r.done)
            val pl = review(ask, pass, polish = true, pickupVerdict = true)
            assertEquals("Brak danych", pl.said().first)
            assertEquals(0, pl.judged)
        }
        // With two requests, only a known failure on the independent part settles the verdict.
        val unknown = review(Advice.Gear(2), unchanged, also = ask, pickupVerdict = true)
        assertEquals("No data", unknown.said().first)
        assertEquals(0, unknown.judged)
        val missed = review(ask, after.copy(apexRpm = 4800.0), also = Advice.Gear(2), pickupVerdict = true)
        assertEquals("Not done", missed.said().first)
        assertEquals(1, missed.judged)
        assertEquals(0, missed.done)
    }

    @Test
    fun aThrottleNotKnownIsNoDataAndNoFailure() {
        for (old in listOf(false, true)) {
            val unknown = review(Advice.BrakeToThrottle(), after.copy(pickupAt = null), old = old)
            assertEquals("No data" to "Back on throttle: no data", unknown.said())
            assertEquals(0, unknown.judged)
            val pl = review(Advice.BrakeToThrottle(), after.copy(pickupAt = null), polish = true, old = old)
            assertEquals("Brak danych" to "Powrót na gaz: brak danych", pl.said())
        }
    }

    /** "Throttle earlier" does ask for the point, so there the metres do judge it. */
    @Test
    fun aThrottlePointIsJudgedInMetres() {
        assertEquals("Done" to "Throttle 11 m earlier", review(Advice.Throttle(10)).said())
    }

    @Test
    fun onlyAThrottlePointCueCanEarnCreditFromAnEarlierPickupAlone() {
        val quicker = after.copy(timeMicros = before.timeMicros - 200_000)
        fun result(advice: Advice, also: Advice? = null): CueResult {
            val cue = Cue(1, 0, 5, CueKind.Corner, "Test", 2, advice, before, also = also)
            return CueResult(
                1, cue, quicker, improved(cue, before, quicker, box), 200_000, Confidence.HIGH,
                outcomeOf(cue, before, quicker, corner, Confidence.HIGH, box),
            )
        }
        val throttle = result(Advice.Throttle(10))
        val exercise = result(Advice.BrakeToThrottle())
        val combined = result(Advice.Gear(2), Advice.BrakeToThrottle())
        for (r in listOf(exercise, combined)) {
            assertTrue(r.improved) // Keep older readers' pickup flag in the event.
            val logged = assertNotNull(CoachEvents.parseResult(CoachEvents.resultText(r)))
            assertTrue(logged.improved)
            assertEquals(Move.NoData, logged.move)
            assertEquals(Move.NoData, r.liveMove)
            assertEquals(Move.NoData, r.copy(outcome = null).liveMove)
        }
        for (book in listOf(Phrases, PolishPhrases)) {
            val lines = CoachLines(book)
            assertTrue(lines.result(throttle).praise)
            assertTrue(lines.result(throttle.copy(outcome = null)).praise)
            assertFalse(lines.result(exercise).praise)
            assertFalse(lines.result(combined).praise)
        }
    }

    @Test
    fun twoInOneCueAreEachMeasuredByTheirOwn() {
        val brake = Advice.BrakeLater(10)
        val braked = after.copy(brakeAt = 490.0)
        assertEquals(
            "Done" to "Braked 10 m later: done · In second gear, third before: done",
            review(brake, braked, also = Advice.Gear(2)).said(),
        )
        assertEquals(
            "Nie zrobione" to "Hamowanie 10 m później: zrobione · Na trójce, jak poprzednio: nie zrobione",
            review(brake, braked.copy(apexRpm = 4800.0), also = Advice.Gear(2), polish = true).said(),
        )
        // The brake is known, the gear is not: the cue as a whole cannot be judged.
        for (old in listOf(false, true)) {
            val part = review(brake, braked.copy(apexRpm = null), also = Advice.Gear(2), old = old)
            assertEquals("No data" to "Braked 10 m later: done · Gear: no data", part.said())
            assertEquals(0, part.judged)
        }
        // The gear is known, the time between the pedals never is; a part not done still decides.
        val pedals = Advice.BrakeToThrottle()
        val both = review(Advice.Gear(2), also = pedals)
        val throttle = "Back on throttle 11 m earlier than before, time between the pedals not measured"
        assertEquals("No data" to "In second gear, third before: done · $throttle", both.said())
        assertEquals(0, both.judged)
        assertEquals("No data", review(brake, braked, also = pedals, old = true).said().first)
        assertEquals("Not done", review(Advice.Gear(2), after.copy(apexRpm = 4800.0), also = pedals).said().first)
    }

    /** No card about the gear or the throttle speaks of the brake point, or gives seconds to a move. */
    @Test
    fun noOtherMeasureStandsIn() {
        val passes = listOf(after, after.copy(pickupAt = null, apexRpm = null), after.copy(brakeAt = 470.0))
        val asks = listOf(Advice.Gear(2), Advice.BrakeToThrottle())
        val cards = asks.flatMap { a -> passes.map { a to it } }.flatMap { (a, pass) ->
            listOf(review(a, pass), review(a, pass, polish = true), review(a, pass, old = true))
        }
        assertEquals(18, cards.size)
        for (outcome in cards.map { it.said().second.orEmpty() }) {
            assertTrue(outcome.isNotBlank())
            assertFalse("Hamowanie" in outcome || "Braked" in outcome, outcome)
            assertFalse(Regex("""\d s\b""").containsMatchIn(outcome), outcome)
        }
    }

    @Test
    fun adviceThisBuildDoesNotKnowHasNoMeasure() {
        val cue = Cue(5, 0, 5, CueKind.Corner, "Turn 2, something new", 2, null, before)
        val result = CoachEvents.Result(5, after, true, -200_000, Confidence.HIGH)
        val card = ReviewedCue(cue, result).card()
        assertEquals("No data" to null, card.verdict to card.outcome)
    }
}
