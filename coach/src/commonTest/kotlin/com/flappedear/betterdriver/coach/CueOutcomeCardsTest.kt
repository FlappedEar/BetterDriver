@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.recorder.RecorderEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The review keeps what the driver did apart from the time it gave (FBBD-530), through the session's log. */
class CueOutcomeCardsTest {
    private val corner = Corner(2, 480.0, 560.0, 152.0, 86.4, Turn.Right)
    private val before = CornerPass(2, 4, 480.0, 560.0, 152.0, 86.4, 8_800_000, pickupAt = 584.0)
    private val target = before.copy(lap = 2, brakeAt = 490.0, timeMicros = 8_500_000)

    private fun pass(brakeAt: Double = 480.0, gain: Long = 0) =
        before.copy(lap = 5, brakeAt = brakeAt, timeMicros = before.timeMicros - gain)

    @Suppress("LongParameterList") // Each test names only what differs from a cue done at High confidence.
    private fun review(
        after: CornerPass,
        advice: Advice = Advice.BrakeLater(10),
        language: CoachLanguage = CoachLanguage.English,
        best: CornerPass? = target,
        confidence: Confidence = Confidence.HIGH,
        old: Boolean = false,
        source: TargetSource? = null,
        cueConfidence: Confidence = Confidence.HIGH,
    ): CueReview {
        val cue = Cue(
            5, 120_000_000L, 5, CueKind.Corner, "Test", 2, advice, before, best, language = language, source = source,
            confidence = cueConfidence,
        )
        val outcome = outcomeOf(cue, before, after, corner, confidence, null)
        val result = CueResult(
            133_000_000L, cue, after, improved(cue, before, after), before.timeMicros - after.timeMicros, confidence,
            outcome = outcome.takeUnless { old },
        )
        return CueReview.of(
            listOf(
                RecorderEvent(cue.tMicros, CoachEvents.CUE, CoachEvents.cueText(cue)),
                RecorderEvent(result.tMicros, CoachEvents.RESULT, CoachEvents.resultText(result)),
            ),
        )
    }

    private fun CueReview.card() = cues.single().card()

    /** The probe of FBBD-545, with what the card must say instead. */
    @Test
    fun complianceAndTimeAreSeparate() {
        for (old in listOf(false, true)) {
            val done = review(pass(brakeAt = 487.0, gain = -200_000), language = CoachLanguage.Polish, old = old)
            val card = done.card()
            assertEquals("Zrobione" to CueVerdictTone.Plain, card.verdict to card.tone)
            assertEquals("Hamowanie 7 m później, 3 m przed najlepszym", card.outcome)
            assertEquals(
                listOf(
                    CueTime("Zakręt 0,20 s wolniej niż przed wskazówką", CueVerdictTone.Loss),
                    CueTime("Zakręt 0,50 s wolniej niż cel", CueVerdictTone.Loss),
                ),
                card.times,
            )
            assertEquals("1 wskazówka · wykonane 1 z 1 · zakręt szybciej 0 z 1 · cel pobity 0 z 1", done.summary)

            val faster = review(pass(gain = 600_000), language = CoachLanguage.Polish, old = old)
            assertEquals("Nie zrobione" to CueVerdictTone.Plain, faster.card().verdict to faster.card().tone)
            assertEquals(
                listOf(
                    CueTime("Zakręt 0,60 s szybciej niż przed wskazówką", CueVerdictTone.Gain),
                    CueTime("Zakręt 0,30 s szybciej niż cel", CueVerdictTone.Gain),
                ),
                faster.card().times,
            )
            assertEquals("1 wskazówka · wykonane 0 z 1 · zakręt szybciej 1 z 1 · cel pobity 1 z 1", faster.summary)
        }
    }

    /**
     * Arek's Hungaroring T5 of 2026-12-02, cue 4, as an old build logged it: "Not yet · 0,60 s gained" on
     * the quickest pass of the drive. The target beaten is said; the wheel shows the front sliding still.
     */
    @Test
    fun aLoggedPassThatBeatTheTargetSaysSo() {
        val cue = "seq=4 lap=5 kind=Corner corner=5 advice=steer_less also=throttle:-20:after=0 " +
            "before=4,2302.0,2381.6,152.5,86.0,7981280,-2.01,2355.2,5907276,70.1,2375.2,2355.0,2381.6,0,0,12.0 " +
            "target=3,2311.9,2388.6,169.0,82.0,7475031,0.00,2386.3,5233397,61.7,2387.5,2359.6,2392.0,0,0,-6.8 " +
            "zone_m=205.4 turn=5 conf=HIGH lang=pl say_ms=3800 text=Piątka"
        val result = "seq=4 corner=5 lap=5 improved=false gain_us=599264 " +
            "after=5,2303.3,2397.2,166.4,91.2,7382016,-0.98,2394.3,5298239,81.4,2384.8,2373.0,2391.9,0,0,29.3 conf=HIGH"
        fun review(more: String) = CueReview.of(
            listOf(RecorderEvent(1, CoachEvents.CUE, cue), RecorderEvent(2, CoachEvents.RESULT, result + more)),
        )
        val old = review("")
        assertEquals("Nie zrobione", old.card().verdict)
        assertEquals(
            "Uciekł przód, wolniej na wejściu: nie zrobione · Gaz 39 m później: zrobione", old.card().outcome,
        )
        assertEquals(
            listOf(
                CueTime("Zakręt 0,60 s szybciej niż przed wskazówką", CueVerdictTone.Gain),
                CueTime("Zakręt 0,09 s szybciej niż cel", CueVerdictTone.Gain),
            ),
            old.card().times,
        )
        assertNull(old.card().problem)
        assertEquals("1 wskazówka · wykonane 0 z 1 · zakręt szybciej 1 z 1 · cel pobity 1 z 1", old.summary)
        assertEquals("Problem nadal widoczny", review(" move=not_done problem=present").card().problem)
    }

    @Test
    fun theTwoOtherCombinationsReadAsTheyWere() {
        val both = review(pass(brakeAt = 490.0, gain = 310_000))
        assertEquals("Done", both.card().verdict)
        assertEquals(
            listOf(
                CueTime("Corner 0.31 s faster than before the cue", CueVerdictTone.Gain),
                CueTime("Corner as quick as the target, within 0.05 s", CueVerdictTone.Plain),
            ),
            both.card().times,
        )
        val neither = review(pass(gain = -80_000))
        assertEquals("Not done", neither.card().verdict)
        assertEquals("Corner 0.08 s slower than before the cue", neither.card().times.first().text)
        assertEquals("1 cue · 0 of 1 done · 0 of 1 corners faster · 0 of 1 beat the target", neither.summary)
    }

    @Test
    fun anotherDriversTargetIsNamed() {
        val ideal = review(pass(gain = 100_000), source = TargetSource.Ideal).card().times.last()
        assertEquals("Corner 0.20 s slower than the target (your theoretical best)", ideal.text)
        val rival = review(pass(gain = 400_000), language = CoachLanguage.Polish, source = TargetSource.Rival)
        assertEquals("Zakręt 0,10 s szybciej niż cel (okrążenie szybszego kierowcy)", rival.card().times.last().text)
    }

    @Test
    fun anAttemptWithoutItsChannelIsNoFailure() {
        for (old in listOf(false, true)) {
            val unknown = review(
                pass(gain = 200_000).copy(pickupAt = null), Advice.Throttle(10), old = old,
            )
            assertEquals("No data", unknown.card().verdict)
            assertEquals(0, unknown.judged)
            // Its time was still measured.
            assertEquals("1 cue · 1 of 1 corners faster · 0 of 1 beat the target", unknown.summary)
        }
    }

    @Test
    fun aPassMeasuredBadlyIsNotCountedAgainstTheTarget() {
        val poor = review(pass(brakeAt = 487.0, gain = 600_000), confidence = Confidence.MEDIUM)
        assertTrue("beat the target" !in poor.summary, poor.summary)
        assertEquals("Corner faster than before the cue", poor.card().times.first().text)
    }

    /** #668: the live coach did not take the target for beaten, so the review must not either. */
    @Test
    fun aTargetMeasuredBadlyIsNotBeatenInTheReview() {
        val poor = target.copy(speedMeasured = false)
        val quick = pass(gain = 600_000)
        val live = review(quick, best = poor)
        assertEquals("1 cue · 0 of 1 done · 1 of 1 corners faster", live.summary)
        assertEquals("Problem gone", live.card().problem)
        // The time before the cue keeps its seconds; the one against the target has none.
        assertEquals(
            listOf("Corner 0.60 s faster than before the cue", "Corner faster than the target"),
            live.card().times.map { it.text },
        )
        // Logged before the field: the cue's own confidence carries the target's doubts.
        val old = review(quick, best = poor, old = true, cueConfidence = Confidence.MEDIUM)
        assertEquals("1 cue · 0 of 1 done · 1 of 1 corners faster", old.summary)
        // The same pass against a target measured well.
        assertEquals("Problem gone, solved your own way", review(quick).card().problem)
        assertTrue("1 of 1 beat the target" in review(quick).summary)
        assertTrue("1 of 1 beat the target" in review(quick, old = true).summary)
    }

    @Test
    fun praiseAndLapTimesAreNoCommands() {
        val lapTime = ReviewedCue(Cue(4, 0, 4, CueKind.LapTime, "1 32 point 4"), null)
        val praise = ReviewedCue(
            Cue(
                6, 0, 5, CueKind.Praise, "Turn 2, that worked", 2, null, before,
                praise = Praise.Worked, praised = pass(gain = 300_000),
            ),
            null,
        )
        val asked = review(pass(brakeAt = 487.0, gain = 200_000)).cues.single()
        val all = CueReview(listOf(asked, lapTime, praise), 0)
        assertEquals(1, all.judged)
        assertEquals("3 cues · 1 of 1 done · 1 of 1 corners faster · 0 of 1 beat the target", all.summary)
        assertNull(praise.move)
        assertEquals(CueCardWords("Praise", CueVerdictTone.Gain, 0), praise.card().words())
        assertEquals(CueCardWords("Lap time", CueVerdictTone.Plain, 0), lapTime.card().words())
    }

    private data class CueCardWords(val verdict: String, val tone: CueVerdictTone, val times: Int)

    private fun CueCard.words() = CueCardWords(verdict, tone, times.size)
}
