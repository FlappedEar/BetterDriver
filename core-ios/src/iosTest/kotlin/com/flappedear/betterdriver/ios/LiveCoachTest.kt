@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.flappedear.betterdriver.ios

import com.flappedear.betterdriver.analysis.line.LinePlan
import com.flappedear.betterdriver.analysis.line.LinePlanStore
import com.flappedear.betterdriver.analysis.line.PlanAdvice
import com.flappedear.betterdriver.analysis.line.PlanCorner
import com.flappedear.betterdriver.analysis.line.PlanPass
import com.flappedear.betterdriver.analysis.line.PlanPoint
import com.flappedear.betterdriver.coach.CoachEvents
import com.flappedear.betterdriver.coach.CoachSettings
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.coach.VoiceMode
import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.recorder.SessionInfo
import com.flappedear.betterdriver.recorder.fake.FakeGnss
import com.flappedear.betterdriver.recorder.log.IosLog
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.timing.circuits.CircuitList
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackJson
import com.flappedear.betterdriver.timing.track.TrackLine
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.writeToFile

/** The live coach on the iPhone says and logs its cues as the Android coach does (FBBD-333). */
class LiveCoachTest {
    private val base = NSTemporaryDirectory() + "live-coach-test-" + NSUUID().UUIDString
    private val sessions = "$base/sessions"
    private val tracks = "$base/tracks"
    private val references = "$base/coach/references"
    private val lines = "$base/coach/lines"
    private val gnss = FakeGnss()
    private val gate = gnss.startFinish
    private val ring = Track(
        id = "ring", name = "Fake ring", center = GeoPoint(gnss.centerLat, gnss.centerLon),
        startFinish = TrackLine(GeoPoint(gate.lat1, gate.lon1), GeoPoint(gate.lat2, gate.lon2)),
    )

    /** Says everything at once, as a voice with nothing playing. */
    private class Speaker : CoachSpeaker {
        val said = mutableListOf<String>()
        override val speaking = false

        /** The output type the phrases go to. */
        var device = "speaker"

        /** Whether the phrases are said from pre-rendered clips (FBBD-48). */
        var clip = false

        override fun say(text: String, speech: CoachSpeech): Boolean {
            said += text
            speech.started(if (device == "speaker") "speaker" else "headset", device, clip)
            speech.ended("done")
            return true
        }
    }

    init {
        NSFileManager.defaultManager.createDirectoryAtPath(tracks, true, null, null)
        NSString.create(string = TrackJson.encode(ring))
            .writeToFile("$tracks/ring.json", true, NSUTF8StringEncoding, null)
    }

    @AfterTest
    fun cleanUp() {
        NSFileManager.defaultManager.removeItemAtPath(base, null)
    }

    /** Three and a half laps of 40 s at 25 Hz, coached with [settings]. */
    private fun coachedSession(settings: CoachSettings, speaker: Speaker): LiveSession {
        val info = SessionInfo(gnss.startUtcMillis, channels = GnssChannels.ALL)
        val session = LiveSession.start(sessions, tracks, CircuitList.Empty, info, receiverHasG = false)
        // iOS reports the set delay as the speaker's latency, so the cues are timed for a measured delay.
        session.startCoach(sessions, references, lines, settings, settings.audioDelayMillis, "speaker", speaker)
        for (n in 0L..(25 * 140)) session.submit(SampleSet(n * 40_000, gnss.fix(n)))
        session.awaitCoach()
        session.awaitCoach()
        return session
    }

    @Test
    fun lapTimesAreSaidAndLoggedWithTheirSound() {
        val speaker = Speaker()
        val session = coachedSession(coachSettings(polish = false, audioDelayMillis = 120), speaker)
        assertNotNull(session.screen().coach?.text, "the coach line shows once the coach runs")
        session.stop()

        val events = SessionStore(sessions).read(session.id).events
        val cues = events.filter { it.kind == CoachEvents.CUE }
        assertEquals(3, cues.size, "three timed laps even with the start on the first fix")
        assertTrue(cues.all { "kind=LapTime" in it.text }, cues.joinToString { it.text })
        assertEquals(cues.size, speaker.said.size)
        val voice = events.filter { it.kind == CoachEvents.VOICE }
        assertEquals(cues.size, voice.size)
        assertTrue("seq=1 path=live" in voice.first().text, voice.first().text)
        assertTrue("out_delay_ms=120 out_delay_src=measured" in voice.first().text, voice.first().text)
        assertEquals(cues.size, events.count { it.kind == CoachEvents.VOICE_END && "end=done" in it.text })
    }

    @Test
    fun aSharedStartConfirmedAtTheFirstSectorStillTimesTheWholeFirstLap() {
        // Only the second layout has a line across the north side, 10 seconds after the start.
        val north = GeoPoint(gnss.centerLat + gnss.radiusM / 111_320.0, gnss.centerLon)
        val alternate = ring.copy(id = "alternate", sectorLines = listOf(TrackLine.across(north, 270.0)))
        NSString.create(string = TrackJson.encode(alternate))
            .writeToFile("$tracks/alternate.json", true, NSUTF8StringEncoding, null)
        val speaker = Speaker()
        val session = coachedSession(coachSettings(polish = false, audioDelayMillis = 0), speaker)
        session.stop()
        val events = SessionStore(sessions).read(session.id).events
        assertTrue(events.any { it.kind == "track" && it.text.startsWith("saved alternate ") })
        assertEquals(3, events.count { it.kind == CoachEvents.CUE && "kind=LapTime" in it.text })
        assertEquals(3, speaker.said.size)
    }

    @Test
    fun aNewOutputMidSessionRetimesTheCuesAndEachCueIsInTheDebugLog() {
        val log = LogLines().capture()
        try {
            val info = SessionInfo(gnss.startUtcMillis, channels = GnssChannels.ALL)
            val session = LiveSession.start(sessions, tracks, CircuitList.Empty, info, receiverHasG = false)
            // 300 ms set in Settings; iOS reports 120 ms for the speaker at the start.
            val settings = coachSettings(polish = false, audioDelayMillis = 300)
            val speaker = Speaker()
            session.startCoach(sessions, references, lines, settings, 120, "speaker", speaker)
            // A headset connects 100 s in, after the first lap times, before the last (FBBD-354); iOS
            // reports no latency for it, so the set delay is used.
            for (n in 0L..(25 * 140)) {
                if (n == 25L * 100) {
                    // The cues asked so far went to the speaker.
                    session.awaitCoach()
                    speaker.device = "bt_a2dp"
                    session.audioDelay(300, measured = false, output = "bt_a2dp")
                }
                session.submit(SampleSet(n * 40_000, gnss.fix(n)))
            }
            session.awaitCoach()
            session.awaitCoach()
            session.stop()
            val logged = log.all()

            val voice = SessionStore(sessions).read(session.id).events.filter { it.kind == CoachEvents.VOICE }
            assertTrue(voice.size >= 2, voice.joinToString { it.text })
            assertTrue("out_delay_ms=120 out_delay_src=measured" in voice.first().text, voice.first().text)
            assertTrue("out_delay_ms=300 out_delay_src=set timed_src=set" in voice.last().text, voice.last().text)
            assertTrue("timed_src=measured" in voice.first().text, voice.first().text)
            // Android's lines, with Android's tags (FBBD-355).
            assertTrue(logged.any { it.startsWith("CoachService: coaching at Fake ring") }, logged.joinToString("\n"))
            val retimed = "CoachService: cues now timed for an audio delay of 300 ms (set) on bt_a2dp"
            assertTrue(retimed in logged, logged.joinToString("\n"))
            val started = logged.filter { Regex("""Voice: live voice start \d+ ms""").matches(it) }
            assertEquals(voice.size, started.size, logged.joinToString("\n"))
        } finally {
            IosLog.sink = null
        }
    }

    @Test
    fun preRenderedCuesAreTimedAndLoggedOnTheClipPath() {
        val log = LogLines().capture()
        try {
            val speaker = Speaker().apply { clip = true }
            val settings = coachSettings(polish = false, audioDelayMillis = 120).copy(voice = VoiceMode.PreRendered)
            val session = coachedSession(settings, speaker)
            session.stop()
            val logged = log.all()
            val voice = SessionStore(sessions).read(session.id).events.filter { it.kind == CoachEvents.VOICE }
            assertTrue(voice.isNotEmpty())
            // As on Android (FBBD-48): said from clips, timed for the clip path's delay.
            val all = voice.joinToString { it.text }
            assertTrue(voice.all { "path=clip" in it.text && "timed_src=measured" in it.text }, all)
            val started = logged.filter { Regex("""Voice: pre-rendered voice start \d+ ms""").matches(it) }
            assertEquals(voice.size, started.size, logged.joinToString("\n"))
        } finally {
            IosLog.sink = null
        }
    }

    @Test
    fun aCueSaidLiveWhileTheClipsAreNotReadyIsMarkedAsAnotherPath() {
        val settings = coachSettings(polish = false, audioDelayMillis = 120).copy(voice = VoiceMode.PreRendered)
        val session = coachedSession(settings, Speaker())
        session.stop()
        val voice = SessionStore(sessions).read(session.id).events.filter { it.kind == CoachEvents.VOICE }
        assertTrue(voice.isNotEmpty())
        val all = voice.joinToString { it.text }
        assertTrue(voice.all { "path=live" in it.text && "timed_src=other_path" in it.text }, all)
    }

    @Test
    fun theNextSessionGetsAReferenceFromTheFirst() {
        coachedSession(coachSettings(polish = true, audioDelayMillis = 0), Speaker()).stop()
        val second = coachedSession(coachSettings(polish = true, audioDelayMillis = 0), Speaker())
        second.stop()
        val reference = IosCoachLibrary(sessions, references).reference(ring, exclude = second.id, plan = null)
        assertNotNull(reference, "built from the first session's laps")
        assertTrue(NSFileManager.defaultManager.fileExistsAtPath("$references/ring.coach.json"))
    }

    @Test
    fun theCoachWorksOnTheLinePlansCorners() {
        val point = PlanPoint(100.0, gnss.centerLat, gnss.centerLon)
        val line = listOf(point, point.copy(progressMeters = 110.0))
        val pass = PlanPass("earlier", "Earlier", 2, 40.0, 6.0, line = line)
        val corner = PlanCorner(
            "c1", "Turn 1", turnsLeft = true, startMeters = 90.0, endMeters = 130.0, gainSeconds = 0.42,
            reference = pass, target = pass, advice = PlanAdvice(brakeMeters = 5.0),
        )
        val plan = LinePlan(
            trackId = "ring", sessionId = "earlier", sessionStartUtcMillis = 1L, identityRevision = 1,
            referenceLapNumber = 2, referenceLapSeconds = 40.0, laps = 3, sessions = 1, corners = listOf(corner),
        )
        assertTrue(LinePlanStore(lines).save(plan))
        assertEquals(plan, LinePlanStore(lines).get("ring"))

        val session = coachedSession(coachSettings(polish = false, audioDelayMillis = 0), Speaker())
        session.stop()
        val events = SessionStore(sessions).read(session.id).events
        val planned = events.filter { it.kind == CoachEvents.PLAN }
        assertEquals(listOf("source=earlier corners=c1 gain_s=0.42"), planned.map { it.text })
    }

    @Test
    fun aReviewedSessionKeepsItsLinePlanForTheCoach() {
        coachedSession(coachSettings(polish = false, audioDelayMillis = 0), Speaker()).stop()
        val second = coachedSession(coachSettings(polish = false, audioDelayMillis = 0), Speaker())
        second.stop()
        // The fake ring's laps are all alike, so whether it makes a plan is the line analysis's call
        // (the demo session's is checked in SessionReviewTest); whatever it made is what is kept.
        val reviewed = ReviewLibrary(base).review(second.id)
        assertEquals(reviewed.linePlan, LinePlanStore(lines).get("ring"))
    }

    @Test
    fun withTheCoachOffThereIsNoCoachLine() {
        val session = coachedSession(CoachSettings(verbosity = Verbosity.Off), Speaker())
        assertNull(session.screen().coach)
        session.stop()
        assertTrue(SessionStore(sessions).read(session.id).events.none { it.kind == CoachEvents.CUE })
    }
}
