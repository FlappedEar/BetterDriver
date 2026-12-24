@file:Suppress("MagicNumber", "LongParameterList")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.timing.gear.GearPull
import com.flappedear.betterdriver.timing.gear.Gearbox
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.SteeringPass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What came of a cue (FBBD-532): done, quicker, target beaten and problem gone, each on its own. */
class CueOutcomeTest {
    private val left =
        Corner(5, brakeAt = 100.0, apexAt = 160.0, entryKmh = 150.0, minKmh = 70.0, turn = Turn.Left, turnNumber = 5)
    private val before = CornerPass(5, 4, 85.0, 160.0, 150.0, 70.0, 6_300_000)
    private val target = CornerPass(5, 3, 100.0, 160.0, 150.0, 70.0, 6_000_000)

    private fun cue(advice: Advice, also: Advice? = null, from: CornerPass = before, to: CornerPass? = target) =
        Cue(4, 0, 5, CueKind.Corner, "", 5, advice, from, to, turn = 5, also = also)

    private fun outcome(
        cue: Cue,
        after: CornerPass,
        confidence: Confidence = Confidence.HIGH,
        gearbox: Gearbox? = null,
    ) = outcomeOf(cue, cue.before!!, after, left, confidence, gearbox)

    private fun after(brakeAt: Double, time: Long) = before.copy(lap = 5, brakeAt = brakeAt, timeMicros = time)

    @Test
    fun doneAndQuickerAreAnsweredApart() {
        val later = cue(Advice.BrakeLater(15))
        fun answers(o: CueOutcome) = o.move to TimeVerdict.of(o.gainMicros)
        assertEquals(Move.Done to TimeVerdict.Faster, answers(outcome(later, after(98.0, 6_100_000))))
        // Done, 0.20 s slower: carried out is not quicker.
        assertEquals(Move.Done to TimeVerdict.Slower, answers(outcome(later, after(98.0, 6_500_000))))
        assertEquals(Move.NotDone to TimeVerdict.Faster, answers(outcome(later, after(85.0, 5_900_000))))
        assertEquals(Move.NotDone to TimeVerdict.Slower, answers(outcome(later, after(85.0, 6_500_000))))
        // Closer than the least the coach acts on: neither quicker nor slower.
        assertEquals(Move.NotDone to TimeVerdict.Level, answers(outcome(later, after(85.0, 6_260_000))))
        assertEquals(TimeVerdict.NoData, TimeVerdict.of(null))
    }

    @Test
    fun theTargetIsBeatenOnlyByAMarginAndOnAMeasuredPass() {
        val later = cue(Advice.BrakeLater(15))
        val own = outcome(later, after(85.0, 5_900_000))
        assertTrue(own.beatTarget && own.ownWay)
        assertEquals(Problem.Gone, own.problem)
        // 0.04 s under the target is within what passes repeat to.
        assertFalse(outcome(later, after(85.0, 5_960_000)).beatTarget)
        // Positions far apart or a speed worked out: the time is not trusted that far.
        assertFalse(outcome(later, after(85.0, 5_900_000), Confidence.MEDIUM).beatTarget)
        val sparse = target.copy(intervalMicros = 400_000)
        assertFalse(outcome(later.copy(target = sparse), after(85.0, 5_900_000)).beatTarget)
        // No target pass (the exercise, FBBD-418): nothing to beat, nothing to compare the problem with.
        val exercise = outcome(cue(Advice.BrakeToThrottle(), to = null), after(85.0, 5_900_000))
        assertNull(exercise.toTargetMicros)
        assertFalse(exercise.beatTarget)
        assertEquals(Problem.NoData, exercise.problem)
        // Done as asked is no "own way", however quick.
        assertFalse(outcome(later, after(98.0, 5_900_000)).ownWay)
        // Still early on the brake and still losing to the target.
        assertEquals(Problem.Present, outcome(later, after(85.0, 6_250_000)).problem)
    }

    @Test
    fun aMissingReadingIsNoDataNotAFailure() {
        val box = Gearbox("probe", listOf(GearPull(2, 290.0, emptyList()), GearPull(3, 200.0, emptyList())), 7450.0)
        val none = after(85.0, 5_900_000)
        val asks = listOf(
            Advice.Throttle(5), Advice.BrakeToThrottle(), Advice.Line(2, turn = Turn.Left), Advice.Gear(2),
            Advice.Steer(SteerAdvice.Less), Advice.Steer(SteerAdvice.Oversteer),
            Advice.Steer(SteerAdvice.OpenEarlier(10)),
        )
        for (ask in asks) {
            val o = outcome(cue(ask), none, gearbox = box)
            assertEquals(Move.NoData, o.move, "$ask")
            assertEquals(Problem.NoData, o.problem, "$ask")
            assertFalse(o.ownWay, "$ask")
            // Its time is still told.
            assertEquals(TimeVerdict.Faster, TimeVerdict.of(o.gainMicros))
        }
        // The gear is read on the pass itself: third where second was asked, then second.
        fun inGear(rpmPerMps: Double) = none.copy(apexRpm = rpmPerMps * none.minKmh / 3.6)
        assertEquals(Move.NotDone, outcome(cue(Advice.Gear(2)), inGear(200.0), gearbox = box).move)
        assertEquals(Move.Done, outcome(cue(Advice.Gear(2)), inGear(290.0), gearbox = box).move)
    }

    @Test
    fun aCueOfTwoIsDoneOnlyWhenBothAreAndUnknownWhenOneIs() {
        val two = cue(Advice.BrakeLater(15), Advice.Throttle(5), from = before.copy(pickupAt = 175.0))
        fun move(brakeAt: Double, pickup: Double?) =
            outcome(two, after(brakeAt, 6_100_000).copy(pickupAt = pickup)).move
        assertEquals(Move.Done, move(98.0, 170.0))
        assertEquals(Move.NotDone, move(98.0, 175.0))
        assertEquals(Move.NoData, move(98.0, null))
        // One part not done is enough to know that the cue was not.
        assertEquals(Move.NotDone, move(85.0, null))
    }

    @Test
    fun aFaultIsReadOnTheWheelWhateverTheTime() {
        fun wheel(push: Double?) = SteeringPass(90.0, 160.0, 140.0, 175.0, 0, false, push)
        val slid = cue(
            Advice.Steer(SteerAdvice.Less), from = before.copy(steering = wheel(40.0)),
            to = target.copy(steering = wheel(10.0)),
        )
        fun quick(push: Double?) = outcome(slid, after(85.0, 5_900_000).copy(steering = wheel(push)))
        // Quicker than the target with the front still sliding: the time counts, the problem stays.
        assertTrue(quick(41.0).beatTarget)
        assertEquals(Problem.Present, quick(41.0).problem)
        assertFalse(quick(41.0).ownWay)
        assertEquals(Problem.Gone, quick(12.0).problem)
        assertEquals(Problem.NoData, quick(null).problem)
    }

    // Arek's drive of 2026-12-02, Hungaroring T5, cue 4, as logged (CueTakeawaysTest).
    private val t5Cue = assertNotNull(
        CoachEvents.parseCue(
            514_416_667,
            "seq=4 lap=5 kind=Corner corner=5 advice=steer_less also=throttle:-20:after=0 " +
                "before=4,2302.0,2381.6,152.5,86.0,7981280,-2.01,2355.2,5907276,70.1,2375.2,2355.0,2381.6,0,0,12.0 " +
                "target=3,2311.9,2388.6,169.0,82.0,7475031,0.00,2386.3,5233397,61.7,2387.5,2359.6,2392.0,0,0,-6.8 " +
                "zone_m=205.4 turn=5 conf=HIGH lang=pl say_ms=3800 text=Piątka",
        ),
    )
    private val t5Result = assertNotNull(
        CoachEvents.parseResult(
            "seq=4 corner=5 lap=5 improved=false gain_us=599264 " +
                "after=5,2303.3,2397.2,166.4,91.2,7382016,-0.98,2394.3,5298239,81.4,2384.8,2373.0,2391.9,0,0,29.3 " +
                "conf=HIGH",
        ),
    )
    private val t5 = Corner(5, 2302.0, 2388.6, 169.0, 82.0, Turn.Left)
    private val t5Outcome = outcomeOf(t5Cue, t5Cue.before!!, t5Result.after, t5, t5Result.confidence)

    /** The advice on the lap after next, from [last], once the cue was judged on [tried] with [outcome]. */
    private fun nextAsks(outcome: CueOutcome, tried: CornerPass, last: CornerPass): List<Advice> {
        val asks = SettledAsks().also { it.judge(outcome, tried) }
        return asks.advice(typicalPass(listOf(t5Cue.before!!, last)), last, t5Cue.target!!, t5, null, null)
    }

    @Test
    fun hungaroringTurnFiveBeatTheTarget() {
        assertFalse(t5Result.improved)
        assertEquals(599_264, t5Outcome.gainMicros)
        assertEquals(93_015, t5Outcome.toTargetMicros)
        assertTrue(t5Outcome.beatTarget)
        // The throttle at the apex was done; the wheel shows the front sliding more, not less: 29.3° of push
        // against 12.0° before and -6.8° on the target. So the time is credited and the slide is not "gone".
        assertEquals(listOf(Move.NotDone, Move.Done), t5Outcome.parts.map { it.move })
        assertEquals(listOf(Problem.Present, Problem.Gone), t5Outcome.parts.map { it.problem })
        assertFalse(t5Outcome.ownWay)
    }

    @Test
    fun hungaroringTurnFiveIsNotCoachedAgainWhileDrivenThatWay() {
        // The next occasion: the corner as on the quick lap. Nothing is asked for.
        assertEquals(emptyList(), nextAsks(t5Outcome, t5Result.after, t5Result.after.copy(lap = 6)))
        // The same technique 0.1 s off the target with the front gripping: neither part of the cue again,
        // nor "throttle earlier" towards a target that this throttle point beat.
        val calm = t5Result.after.steering!!.copy(pushDeg = -4.0)
        val slower = t5Result.after.copy(lap = 6, timeMicros = 7_575_031, steering = calm)
        assertTrue(recentAdvice(slower, slower, t5Cue.target!!, t5).any { it is Advice.Throttle })
        assertTrue(nextAsks(t5Outcome, t5Result.after, slower).none { it is Advice.Throttle || it is Advice.Steer })
        // Back on the throttle where he was before the cue: the problem is back, and said.
        val rushed = slower.copy(pickupAt = t5Cue.before!!.pickupAt)
        assertTrue(nextAsks(t5Outcome, t5Result.after, rushed).any { it is Advice.Throttle && it.earlierMeters < 0 })
        // Slower with the front sliding: judged on that pass, and said.
        val slides = slower.copy(steering = t5Result.after.steering)
        assertEquals(
            listOf<Advice>(Advice.Steer(SteerAdvice.Less)),
            nextAsks(t5Outcome, t5Result.after, slides).filterIsInstance<Advice.Steer>(),
        )
    }

    @Test
    fun settledAdviceComesBackWithItsProblemOrAQuickerTarget() {
        val later = cue(Advice.BrakeLater(15))
        val own = after(85.0, 5_900_000)
        val asks = SettledAsks().also { it.judge(outcome(later, own), own) }
        val ask = Advice.BrakeLater(15)
        val slower = own.copy(lap = 6, timeMicros = 6_200_000)
        assertTrue(asks.holds(ask, slower, target, left, null))
        // Earlier on the brake than the pass that settled it: the problem is back.
        assertFalse(asks.holds(ask, slower.copy(brakeAt = 70.0), target, left, null))
        // Somebody braked later and was quicker still.
        assertFalse(asks.holds(ask, slower, target.copy(timeMicros = 5_800_000), left, null))
        // Other advice in the corner was never settled.
        assertFalse(asks.holds(Advice.CarrySpeed(5), slower, target, left, null))
        // "Brake earlier" is the same brake point: asked for only when it is off the pass that settled it.
        assertTrue(asks.holds(Advice.BrakeEarlier(10), slower, target, left, null))
        val deep = slower.copy(brakeAt = 110.0, minKmh = 60.0)
        assertFalse(asks.holds(Advice.BrakeEarlier(10), deep, target, left, null))
        // A pass that lacks the reading settles nothing; a later try that fails opens it again.
        val throttle = cue(Advice.Throttle(5), from = before.copy(pickupAt = 175.0), to = target.copy(pickupAt = 170.0))
        val blind = SettledAsks().also { it.judge(outcome(throttle, own), own) }
        assertFalse(blind.holds(Advice.Throttle(5), slower, target, left, null))
        asks.judge(outcome(later, after(85.0, 6_250_000)), slower)
        assertFalse(asks.holds(ask, slower, target, left, null))
    }

    @Test
    fun brakingTooDeepAfterLaterWasSettledIsCoached() {
        val own = after(85.0, 5_900_000)
        val asks = SettledAsks().also { it.judge(outcome(cue(Advice.BrakeLater(15)), own), own) }
        fun next(last: CornerPass) = asks.advice(last, last, target, left, null, null)
        // Past the target's point and slow at the apex: a new problem, said as what it is.
        val deep = own.copy(lap = 6, brakeAt = target.brakeAt + 12, minKmh = target.minKmh - 8, timeMicros = 6_300_000)
        assertTrue(next(deep).first() is Advice.BrakeEarlier, "${next(deep)}")
        // As he settled it but slow at the apex: the brake point stays unsaid, the speed is asked for.
        val slow = own.copy(lap = 6, minKmh = target.minKmh - 8, timeMicros = 6_300_000)
        assertTrue(next(slow).first() is Advice.CarrySpeed, "${next(slow)}")
    }

    @Test
    fun theOutcomeIsLoggedAndOlderLogsStillRead() {
        val own = after(85.0, 5_900_000)
        val later = cue(Advice.BrakeLater(15))
        val r = CueResult(1, later, own, false, 400_000, Confidence.HIGH, outcome(later, own))
        val text = CoachEvents.resultText(r)
        assertTrue(text.endsWith(" conf=HIGH move=not_done problem=gone comparable=true"), text)
        val back = assertNotNull(CoachEvents.parseResult(text))
        assertEquals(Triple(false, Move.NotDone, Problem.Gone), Triple(back.improved, back.move, back.problem))
        assertEquals(true, back.comparable)
        // The target's sampling is not in the log: only the field says the comparison was not trusted.
        val sparse = later.copy(target = target.copy(intervalMicros = 400_000))
        val doubtful = CueResult(1, sparse, own, false, 400_000, Confidence.HIGH, outcome(sparse, own))
        assertEquals(false, CoachEvents.parseResult(CoachEvents.resultText(doubtful))?.comparable)
        val exercise = cue(Advice.BrakeToThrottle(), to = null)
        val alone = CueResult(1, exercise, own, false, 400_000, Confidence.HIGH, outcome(exercise, own))
        assertFalse("comparable" in CoachEvents.resultText(alone))
        assertNull(t5Result.comparable)
        assertNull(t5Result.move)
        assertNull(t5Result.problem)
    }

    @Test
    fun theDriversOwnWayIsPraisedInBothLanguages() {
        assertEquals("Turn 5, faster your way", Phrases.praise(left, Praise.OwnWay))
        assertEquals("Piątka, szybciej po swojemu", PolishPhrases.praise(left, Praise.OwnWay))
        assertTrue(CueClips.covers("Turn 5, faster your way"))
        assertTrue(CueClips.covers("Piątka, szybciej po swojemu", PolishPhrases))
        val own = after(85.0, 5_900_000)
        val praise = Cue(
            5, 0, 5, CueKind.Praise, "Turn 5, faster your way", 5, before = before, turn = 5,
            praise = Praise.OwnWay, praised = own,
        )
        val text = CoachEvents.cueText(praise)
        assertEquals(praise, CoachEvents.parseCue(0, text))
        // A build before FBBD-532 reads a praise it knows, and a true sentence: quicker than before the cue.
        assertTrue(" praise=Worked own_way=1 " in text, text)
        assertEquals("0.40 s faster than before the cue", ReviewedCue(praise, null).outcome())
    }

    @Test
    fun theCoachLineSaysWhichItWas() {
        val later = cue(Advice.BrakeLater(15))
        fun line(o: CueOutcome, a: CornerPass, c: Cue = later, book: PhraseBook = Phrases) =
            CoachLines(book).result(CueResult(1, c, a, false, o.gainMicros, Confidence.HIGH, o))
        fun words(o: CueOutcome, a: CornerPass, c: Cue = later) = line(o, a, c, PolishPhrases).text.orEmpty()
        val own = after(83.0, 5_900_000)
        assertEquals(
            CoachStatus("T5", "Braked 2 m earlier · your way ✓ · −0.40 s", praise = true),
            line(outcome(later, own), own),
        )
        val pl = words(outcome(later, own), own)
        assertTrue(pl.endsWith("· po swojemu ✓ · −0,40 s"), pl)
        val slow = after(83.0, 6_250_000)
        assertEquals(CoachStatus("T5", "Braked 2 m earlier · not yet", dim = true), line(outcome(later, slow), slow))
        val throttle = cue(Advice.Throttle(5, afterApex = 5))
        assertEquals("Throttle 5 metres after the apex · no data", line(outcome(throttle, own), own, throttle).text)
        assertTrue(words(outcome(throttle, own), own, throttle).endsWith(" · brak danych"))
        // T5: quicker than the target with the front still sliding, its time shown, not praised.
        val five = CoachLines(PolishPhrases)
            .result(CueResult(1, t5Cue, t5Result.after, false, 599_264, Confidence.HIGH, t5Outcome))
        assertTrue(five.text.orEmpty().endsWith(" · jeszcze nie · −0,60 s"), five.text)
        assertFalse(five.praise)
    }
}
