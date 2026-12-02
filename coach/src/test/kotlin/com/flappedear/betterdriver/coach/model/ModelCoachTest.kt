@file:Suppress("MagicNumber") // Made-up sessions.

package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.coach.CoachLanguage
import com.flappedear.betterdriver.timing.venue.VenueJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The model line's coaching loop on a made-up venue with made-up drives (FBBD-514): nothing here
 * is a real track or a real lap.
 */
class ModelCoachTest {
    private fun following(task: ModelTask?) =
        task?.let { ModelTrack.with(ModelTrack.centre(), it) } ?: ModelTrack.centre()

    private fun ModelSession.results() = texts("result id=")

    @Test
    fun oneTaskIsGivenAskedAndJudgedFaster() {
        val s = ModelSession()
        val task = s.untilTask()
        // The layout was recognised first, and nothing was advised before three passes at pace.
        assertTrue(s.events.first().contains("layout=A>B>"))
        assertEquals(2, s.texts("reason=too_few_passes").size)
        // A model target: its own origin, with what it stands on.
        val given = s.texts("decision=task").single()
        for (part in listOf("origin=model", "geom=", "layout=", "cond=", "car=test-1", "predicted_s=")) {
            assertTrue(part in given, given)
        }
        assertTrue(task.predictedSeconds >= 0.05 && task.predictedSeconds <= task.fullSeconds)
        // He makes the change on the laps he is asked.
        s.laps(3, ::following)
        val faster = s.results().first { "DoneFaster" in it }
        assertTrue("predicted_s=" in faster && "measured_s=" in faster, faster)
        // Observation mode: written down, never said.
        assertTrue(s.cues.isEmpty())
        assertTrue(s.texts("cue id=${task.id} observed").isNotEmpty())
        assertTrue("heard=false" in faster)
        // One task at a time.
        assertTrue(s.texts("decision=task").size <= s.results().size + 1)
    }

    @Test
    fun offTheVenueAndBackOnTheSameLayoutKeepsThePasses() {
        // FBBD-525 (Hungaroring sim drive): after a reset the model counted from lap 1 again.
        val s = ModelSession()
        val task = s.untilTask()
        val before = s.texts("reason=too_few_passes").size
        s.offVenue(30)
        // The open task goes, as on any loss of the car's place; the passes stay.
        assertTrue(s.texts("invalidated id=${task.id} reason=layout_lost").isNotEmpty(), s.events.joinToString("\n"))
        assertTrue(s.texts("paused reason=off_venue").isNotEmpty(), s.events.joinToString("\n"))
        s.laps(3)
        assertTrue(s.texts("restart reason=").isEmpty(), s.events.joinToString("\n"))
        assertEquals(before, s.texts("reason=too_few_passes").size, s.events.joinToString("\n"))
        assertNotNull(s.coach.task, s.events.joinToString("\n"))
    }

    @Test
    fun aChangeNotMadeIsAskedThreeTimesThenLeft() {
        val s = ModelSession()
        val task = s.untilTask()
        s.laps(5)
        val judged = s.results().filter { "id=${task.id} " in it && "not_asked" !in it }
        assertEquals(3, judged.size, s.events.joinToString("\n"))
        assertTrue(judged.all { "outcome=NotDone" in it })
        // Given up for today: whatever is asked next, it is not the same change again.
        assertTrue(s.coach.task?.key != task.key)
    }

    @Test
    fun aChangeMadeWithNoGainShownIsNotCalledAGain() {
        val s = ModelSession()
        val task = s.untilTask()
        // He makes the change but drives the lap 3 % off his pace.
        repeat(2) { s.lap(following(s.coach.task?.takeIf { it.id == task.id }), pace = 0.9 * 0.97) }
        val judged = s.results().first { "not_asked" !in it }
        assertTrue("outcome=DoneNoGain" in judged || "outcome=Inconclusive" in judged, judged)
        assertFalse("DoneFaster" in judged)
    }

    @Test
    fun aHoleInThePositionMakesThePassSayNothing() {
        val s = ModelSession()
        val task = s.untilTask()
        s.lap(ModelTrack.centre())
        // The receiver drops out for four seconds inside the task's complex.
        val lapSeconds = ModelTrack.lapMicros(ModelTrack.centre()) / 1e6
        val at = lapSeconds * task.lapMeters / ModelTrack.lap.lengthMeters
        s.lap(following(task), drop = at - 2.0..at + 2.0)
        s.lap(ModelTrack.centre())
        val nothing = s.results().any { "outcome=Inconclusive" in it && "no_clean_pass" in it }
        assertTrue(nothing, s.events.joinToString("\n"))
        assertFalse(s.results().any { "DoneFaster" in it })
    }

    @Test
    fun rainAfterDryDropsTheTaskAtOnce() {
        val s = ModelSession()
        s.conditions("dry")
        val task = s.untilTask()
        s.conditions("wet")
        assertNull(s.coach.task)
        assertTrue(s.events.last().contains("invalidated id=${task.id} reason=conditions"))
        // Wet laps start from nothing: no target from the dry is used.
        s.laps(2)
        assertTrue(s.texts("decision=task").size == 1)
        val wet = s.untilTask()
        assertEquals("wet", wet.versions.conditions)
        assertEquals("dry", task.versions.conditions)
    }

    @Test
    fun anAnswerThatComesTooLateChangesNothing() {
        val s = ModelSession(answers = false)
        s.laps(6)
        assertNull(s.coach.task)
        assertTrue(s.texts("given up").size >= 3)
        assertTrue(s.texts("decision=").isEmpty())
    }

    @Test
    fun anAnswerForOtherConditionsIsDropped() {
        var kept: ModelJob? = null
        val coach = ModelCoach(ModelTrack.venue(), ModelTrack.options) { kept = it }
        val events = mutableListOf<String>()
        var clock = 0L
        fun lap() {
            for (fix in ModelTrack.drive(ModelTrack.centre(), clock)) {
                events += coach.fix(fix.tMicros, fix.lat, fix.lon, fix.speedMps).events.map { it.text }
            }
            clock += ModelTrack.lapMicros(ModelTrack.centre())
        }
        coach.conditions("dry", 0)
        repeat(3) { lap() }
        val job = assertNotNull(kept)
        events += coach.conditions("wet", clock).map { it.text }
        // The old answer arrives after the rain: it is for a track that is no more.
        coach.deliver(runModelJob(job, ModelTrack.cars, ModelTrack.options))
        lap()
        assertNull(coach.task)
        assertTrue(events.none { "decision=task" in it })
    }

    @Test
    fun liveAndReplayWriteTheSameRecord() {
        fun run(live: Boolean): List<String> {
            val s = ModelSession(live = live)
            s.laps(7, ::following)
            return s.events
        }
        val replay = run(live = false)
        assertEquals(replay, run(live = true))
        // And the same laps again give the same task: two changes worth the same never swap.
        assertEquals(replay, run(live = false))
        assertTrue(replay.any { "decision=task" in it })
    }

    @Test
    fun aConeChicaneMutesItsComplexOnly() {
        val s = ModelSession(venue = ModelTrack.venue(listOf(ModelTrack.chicane)))
        s.laps(6)
        val muted = s.texts("muted").map { it.substringAfter("complex=").substringBefore(" ") }.toSet()
        assertEquals(setOf("0"), muted, s.events.joinToString("\n"))
        // The rest of the lap is still studied.
        assertTrue(s.texts("study").any { "complex=2 " in it && "advised=" in it })
        assertTrue(s.texts("decision=task").none { "complex=0 " in it })
    }

    @Test
    fun spokenModeGivesTheCueInTime() {
        val s = ModelSession(speak = true)
        val task = s.untilTask()
        s.laps(2, ::following)
        val cue = s.cues.first()
        assertEquals(task.id, cue.task.id)
        assertTrue(s.texts("cue id=${task.id} said").isNotEmpty())
        assertTrue(s.results().any { "heard=true" in it })
        assertEquals("In the right, stay further right", task.words.english)
        assertEquals("W prawym, bardziej w prawo", task.words.said(CoachLanguage.Polish))
        assertEquals(task.words.english, task.words.said(CoachLanguage.English))
    }

    @Test
    fun aCueWaitsWhileSomethingElseIsBeingSaid() {
        val s = ModelSession(speak = true, voiceBusy = true)
        val task = s.untilTask()
        s.laps(2, ::following)
        // Never said over another phrase, and a lap he was not asked on is no attempt.
        assertTrue(s.cues.isEmpty())
        assertTrue(s.texts("cue id=${task.id}").isEmpty())
        assertTrue(s.results().all { "not_asked" in it }, s.results().joinToString("\n"))
    }

    @Test
    fun aCarNotYetKnownGetsNoAdvice() {
        val calm = CarModelSource { CarModel(ModelTrack.shownCar, "calm", known = false) }
        val coach = ModelCoach(ModelTrack.venue(), ModelTrack.options) { }
        var job: ModelJob? = null
        val watching = ModelCoach(ModelTrack.venue(), ModelTrack.options) { job = it }
        var clock = 0L
        repeat(5) {
            for (fix in ModelTrack.drive(ModelTrack.centre(), clock)) {
                watching.fix(fix.tMicros, fix.lat, fix.lon, fix.speedMps)
            }
            clock += ModelTrack.lapMicros(ModelTrack.centre())
        }
        val answer = runModelJob(assertNotNull(job), calm, ModelTrack.options)
        assertNull(answer.task)
        assertEquals("car_unknown", answer.reason)
        assertNull(coach.task)
    }

    @Test
    fun aTaskIsKeptAsJsonWithItsVersions() {
        val task = ModelSession().untilTask()
        val json = kotlinx.serialization.json.Json.encodeToString(ModelTask.serializer(), task)
        assertEquals(task, kotlinx.serialization.json.Json.decodeFromString(ModelTask.serializer(), json))
        assertEquals(ModelTrack.venue().geometryVersion, task.versions.geometry)
        assertNotNull(VenueJson.decodeOrNull(VenueJson.encode(ModelTrack.venue())))
    }
}
