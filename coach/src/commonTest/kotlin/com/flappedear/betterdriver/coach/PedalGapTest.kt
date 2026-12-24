@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.corners.BrakingProvenanceInferred
import com.flappedear.betterdriver.analysis.corners.BrakingProvenanceMeasured
import com.flappedear.betterdriver.analysis.driving.DrivingState
import com.flappedear.betterdriver.analysis.driving.DrivingStateInterval
import com.flappedear.betterdriver.analysis.driving.LapDrivingStates
import com.flappedear.betterdriver.analysis.laps.LapReferenceIssue
import com.flappedear.betterdriver.analysis.laps.LapSession
import com.flappedear.betterdriver.analysis.laps.LapSessionStatus
import com.flappedear.betterdriver.analysis.laps.TimedLap
import com.flappedear.betterdriver.analysis.learning.brakeToThrottleGaps
import com.flappedear.betterdriver.analysis.segments.ApprovedSegments
import com.flappedear.betterdriver.analysis.segments.LapSectorTimes
import com.flappedear.betterdriver.analysis.segments.SectorTime
import com.flappedear.betterdriver.analysis.segments.TrackSegment
import com.flappedear.betterdriver.analysis.segments.TrackSegmentType
import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.recorder.RecorderEvent
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The time between the pedals on a brake-to-throttle card (FBBD-556): the seconds of the very pass after
 * the cue, found by when it was driven, and no data wherever that is not certain. On hand-made laps of
 * 100 s at 10 m/s through two corners: c1 from 10 to 20 s, c2 from 24 to 34 s.
 */
class PedalGapTest {
    private val corners = listOf("c1" to 100.0..200.0, "c2" to 240.0..340.0)
    private val origin = 5_000_000L

    /** What differs between the test sessions. */
    private class Laps(
        /** Seconds off both pedals at c1, lap by lap; c2 always has 0.7. */
        val gaps: List<Double> = listOf(1.1, 0.12, 0.9, 0.5),
        val issues: Map<Int, LapReferenceIssue> = emptyMap(),
        val provenance: String = BrakingProvenanceMeasured,
        /** Seconds the car stood between lap 1 and lap 2. */
        val pause: Double = 0.0,
        /** Seconds recorded before lap 1. */
        val offset: Double = 0.0,
    )

    private fun Laps.start(lap: Int) = offset + (lap - 1) * 100.0 + if (lap > 1) pause else 0.0

    /** Brake off at 11 s for c1 and at 25 s for c2, the throttle back a gap later. */
    private fun Laps.states(lap: Int): LapDrivingStates {
        val t0 = start(lap)
        val gap = gaps[lap - 1]
        val ends = listOf(
            6.0 to DrivingState.FullThrottle, 11.0 to DrivingState.Braking, 11.0 + gap to DrivingState.Coasting,
            21.0 to DrivingState.Accelerating, 25.0 to DrivingState.Braking, 25.7 to DrivingState.Coasting,
            100.0 to DrivingState.Accelerating,
        )
        var from = 0.0
        val intervals = ends.flatMap { (to, state) ->
            // In stretches of a quarter of a second at most, as between positions.
            val at = generateSequence(from) { it + 0.25 }.takeWhile { it < to - 1e-9 }.toList() + to
            from = to
            at.zipWithNext { a, b -> DrivingStateInterval(t0 + a, t0 + b, a * 10, b * 10, state) }
        }
        return LapDrivingStates(lap, intervals, provenance, lengthMeters = 1_000.0)
    }

    private fun Laps.analysis(): SessionAnalysis {
        val numbers = gaps.indices.map { it + 1 }
        val timed = numbers.map {
            TimedLap(it, start(it), start(it) + 100, 100.0, referenceIssue = issues[it] ?: LapReferenceIssue.None)
        }
        val segments = corners.map { (id, at) ->
            TrackSegment(id, id, TrackSegmentType.Corner, at.start, at.endInclusive)
        }
        val times = numbers.map { lap ->
            LapSectorTimes(
                lap,
                sectors = segments.map { s ->
                    val from = s.startProgressMeters
                    val to = s.endProgressMeters
                    SectorTime(
                        s.id, s.name, s.type, from, to,
                        startTime = start(lap) + from / 10, endTime = start(lap) + to / 10, seconds = 10.0,
                    )
                },
            )
        }
        return SessionAnalysis(
            LapSession(LapSessionStatus.Available, timedLaps = timed, fastestLapIndex = 0),
            segments = ApprovedSegments(segments, "test"),
            lapTimes = times,
            drivingStates = numbers.map { states(it) },
        )
    }

    /** A brake-to-throttle cue on a lap of the analysis, and the result the coach logged after the corner. */
    private data class Said(
        val lap: Int,
        val cornerId: String? = "c1",
        val corner: Int = 1,
        /** The coach's own lap number: the out lap is its first. */
        val live: Int = lap + 1,
        val beforeLive: Int = live - 1,
        val apex: Boolean = true,
        val advice: Advice = Advice.BrakeToThrottle(),
        val also: Advice? = null,
        val language: CoachLanguage = CoachLanguage.English,
        val confidence: Confidence = Confidence.HIGH,
        /** How much quicker than the pass before; negative: slower. */
        val gainMicros: Long = 200_000,
        /** Changes the logged result, as an older build wrote it. */
        val logged: (String) -> String = { it },
    )

    /** The coach's window: 2 to 19 s of the lap at c1, 16 to 33 s at c2, so that one reaches back into c1. */
    private fun Laps.events(s: Said): List<RecorderEvent> {
        val (from, to) = if (s.corner == 1) 2.0 to 19.0 else 16.0 to 33.0
        fun micros(t: Double) = origin + ((start(s.lap) + t) * 1e6).roundToLong()
        val time = ((to - from) * 1e6).toLong()
        val before = CornerPass(
            s.corner, s.beforeLive, 60.0, 150.0, 140.0, 60.0, time + s.gainMicros, pickupAt = 160.0,
        )
        val after = before.copy(
            lap = s.live, timeMicros = time, pickupAt = 149.0, apexMicros = 12_000_000L.takeIf { s.apex },
        )
        val cue = Cue(
            7, micros(1.0), s.live, CueKind.Corner, "Test", s.corner, s.advice, before, also = s.also,
            cornerId = s.cornerId, language = s.language,
        )
        val result = CueResult(
            micros(to), cue, after, improved(cue, before, after), before.timeMicros - after.timeMicros, s.confidence,
            outcomeOf(cue, before, after, Corner(s.corner, 60.0, 150.0, 140.0, 60.0, Turn.Left), s.confidence),
        )
        return listOf(
            RecorderEvent(cue.tMicros, CoachEvents.CUE, CoachEvents.cueText(cue)),
            RecorderEvent(result.tMicros, CoachEvents.RESULT, s.logged(CoachEvents.resultText(result))),
        )
    }

    private fun Laps.review(vararg said: Said): CueReview =
        CueReview.of(said.flatMap { events(it) }).withPedalGaps(analysis(), origin)

    private fun Laps.gap(said: Said): PedalGap? = review(said).cues.single().pedals

    private fun CueReview.said() = cues.single().card().let { it.verdict to it.outcome }

    @Test
    fun theCardSaysTheSecondsOfThePassAfterTheCue() {
        val laps = Laps()
        val closed = laps.review(Said(2))
        assertEquals("Done" to "0.12 s between the pedals, 1.10 s before", closed.said())
        assertEquals(1, closed.judged)
        assertEquals(1, closed.done)
        val pl = laps.review(Said(2, language = CoachLanguage.Polish))
        assertEquals("Zrobione" to "0,12 s między pedałami, poprzednio 1,10 s", pl.said())
        // Shorter, but still off both pedals.
        val left = laps.review(Said(4))
        assertEquals("Not done" to "0.50 s between the pedals, 0.90 s before", left.said())
        assertEquals(1, left.judged)
        assertEquals(0, left.done)
        assertEquals("Nie zrobione", laps.review(Said(4, language = CoachLanguage.Polish)).said().first)
        // The pedals' times do not hang on how well the positions were measured.
        assertEquals(closed.said(), laps.review(Said(2, confidence = Confidence.MEDIUM)).said())
    }

    @Test
    fun eachCueHasItsOwnPassAndNeverTheSessionsMedian() {
        val review = Laps(listOf(1.1, 0.12, 0.9, 0.5, 0.9)).review(Said(2), Said(4))
        val measured = review.cues.map { assertNotNull(it.pedals) }
        assertEquals(0.12, measured[0].seconds, 1e-6)
        assertEquals(0.5, measured[1].seconds, 1e-6)
        assertEquals(0.9, assertNotNull(measured[1].beforeSeconds), 1e-6)
    }

    /** 299, 300 and 301 ms are told apart wherever in the session they are driven, as the analysis tells them. */
    @Test
    fun theVerdictTurnsAtTheSameMicrosecondAsTheAnalysiss() {
        for (offset in listOf(0.0, 1.1, 8.7, 61.04, 123.456789, 599.960001, 3_599.999999)) {
            for ((micros, move) in listOf(299_000L to Move.Done, 300_000L to Move.NotDone, 301_000L to Move.NotDone)) {
                val laps = Laps(listOf(1.1, micros / 1e6), offset = offset)
                val cue = laps.review(Said(2)).cues.single()
                assertEquals(PedalGap(micros, 1_100_000L), cue.pedals, "$micros at $offset")
                assertEquals(move, cue.move, "$micros at $offset")
                // The lap before has a gap too.
                val counted = brakeToThrottleGaps(laps.analysis()).corners.first().passesWithGap - 1
                assertEquals(if (move == Move.NotDone) 1 else 0, counted, "$micros at $offset")
            }
        }
    }

    @Test
    fun overlappingPedalsAreDone() {
        val gap = assertNotNull(Laps(listOf(1.1, 0.0)).gap(Said(2)))
        assertEquals(PedalGap(0L, 1_100_000L), gap)
        assertEquals(Move.Done, gap.move)
    }

    @Test
    fun theCornersTimeIsJudgedApart() {
        for (gain in listOf(-200_000L, 200_000L)) {
            val said = Said(2, gainMicros = gain)
            val plain = CueReview.of(Laps().events(said)).cues.single()
            val measured = Laps().review(said).cues.single()
            assertEquals("Done", measured.card().verdict)
            assertEquals(plain.times(), measured.times())
            assertEquals(gain, measured.gainMicros)
            assertEquals(if (gain > 0) CueVerdictTone.Gain else CueVerdictTone.Loss, measured.times().single().tone)
        }
    }

    @Test
    fun theCornerIsTheOneLoggedOrTheOneDrivenAtTheApex() {
        // The window at c2 reaches back into c1: the id tells, or without one where the car was slowest.
        for (id in listOf("c2", null)) {
            val gap = assertNotNull(Laps().gap(Said(2, cornerId = id, corner = 2)), "id $id")
            assertEquals(0.7, gap.seconds, 1e-6)
        }
        // A corner the track no longer has, and one whose brake was let off before this window.
        assertNull(Laps().gap(Said(2, cornerId = "c9")))
        assertNull(Laps().gap(Said(2, cornerId = "c1", corner = 2)))
        // Neither an id nor the apex: which of the two it was is not known.
        assertNull(Laps().gap(Said(2, cornerId = null, corner = 2, apex = false)))
    }

    @Test
    fun aRestartedCoachsLapNumbersDoNotMislead() {
        val laps = Laps()
        // Laps 2 and 4 of the session, both the coach's lap 3 to it, with the same cue number.
        val review = laps.review(Said(2), Said(4, live = 3))
        assertEquals(listOf(0.12, 0.5), review.cues.map { decimalsOf(it.pedals?.seconds) })
        assertEquals(listOf(1.1, 0.9), review.cues.map { decimalsOf(it.pedals?.beforeSeconds) })
    }

    private fun decimalsOf(v: Double?) = v?.let { kotlin.math.round(it * 100) / 100 }

    @Test
    fun aPassNotKnownForCertainIsLeftOut() {
        // The lap itself does not count: no gap, and no other lap's instead.
        val cut = Laps(issues = mapOf(2 to LapReferenceIssue.GpsGap))
        val none = cut.review(Said(2))
        assertEquals("No data", none.said().first)
        assertEquals(0, none.judged)
        // The pass before the cue: on a lap that does not count, or not known for a stop in between.
        for (laps in listOf(Laps(issues = mapOf(1 to LapReferenceIssue.InLap)), Laps(pause = 40.0))) {
            assertEquals("Done" to "0.12 s between the pedals", laps.review(Said(2)).said())
            val pl = laps.review(Said(2, language = CoachLanguage.Polish))
            assertEquals("Zrobione" to "0,12 s między pedałami", pl.said())
        }
        // Two laps back, as after a cooled-down one, is still a known lap.
        val back = assertNotNull(Laps().gap(Said(3, beforeLive = 2)))
        assertEquals(1.1, assertNotNull(back.beforeSeconds), 1e-6)
        assertNull(assertNotNull(Laps().gap(Said(1, beforeLive = 1))).beforeSeconds)
    }

    @Test
    fun withoutBothPedalsThereIsNoDataAndNoSeconds() {
        val inferred = Laps(provenance = BrakingProvenanceInferred).review(Said(2))
        val metres = "Back on throttle 11 m earlier than before, time between the pedals not measured"
        assertEquals("No data" to metres, inferred.said())
        assertEquals(0, inferred.judged)
        assertFalse("done" in inferred.summary, inferred.summary)
    }

    @Test
    fun anOldLogIsMeasuredTooAndItsPickupVerdictIsIgnored() {
        val fields = listOf<(String) -> String>(
            { it.replace(Regex(" (move|problem)=\\S+"), "") },
            { it.replace(" move=no_data", " move=done") },
            { it.replace(" move=no_data", " move=not_done") },
        )
        for (old in fields) {
            assertEquals("Done", Laps().review(Said(2, logged = old)).said().first)
            assertEquals("Not done", Laps().review(Said(4, logged = old)).said().first)
            val unmeasured = Laps(provenance = BrakingProvenanceInferred).review(Said(2, logged = old))
            assertEquals("No data", unmeasured.said().first)
        }
    }

    @Test
    fun eachPartOfACombinedCueIsJudgedByItsOwnMeasure() {
        val gear = { n: Int -> { text: String -> "$text gear_before=3 gear=$n" } }
        val both = Said(2, advice = Advice.Gear(2), also = Advice.BrakeToThrottle())
        val seconds = "0.12 s between the pedals, 1.10 s before"
        assertEquals(
            "Done" to "In second gear, third before: done · $seconds: done",
            Laps().review(both.copy(logged = gear(2))).said(),
        )
        assertEquals(
            "Not done" to "In third gear, as before: not done · $seconds: done",
            Laps().review(both.copy(logged = gear(3))).said(),
        )
        // The gear is not known, the pedals are: the cue as a whole is not.
        assertEquals("No data" to "Gear: no data · $seconds: done", Laps().review(both).said())
        val late = Laps().review(both.copy(lap = 4, live = 5, beforeLive = 4, logged = gear(2)))
        assertEquals("Not done", late.said().first)
    }

    @Test
    fun onlyABrakeToThrottleCueDrivenAgainHasTheSessionAnalysed() {
        val laps = Laps()
        val others = listOf(
            CueReview.of(laps.events(Said(2, advice = Advice.BrakeLater(10)))),
            CueReview.of(laps.events(Said(2)).take(1)),
            CueReview(emptyList(), 0),
        )
        for (r in others) assertSame(r, r.measured("s", { fail("tracks read") }) { fail("samples read") })
    }

    @Test
    fun aSessionThatCannotBeReadKeepsItsReview() {
        val review = CueReview.of(Laps().events(Said(2)))
        val kept = review.measured("s", { emptyList() }) { error("damaged") }
        assertEquals(review, kept)
        assertTrue(kept.cues.isNotEmpty())
    }
}
