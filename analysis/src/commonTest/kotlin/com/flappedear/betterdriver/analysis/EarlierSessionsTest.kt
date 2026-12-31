package com.flappedear.betterdriver.analysis

import com.flappedear.betterdriver.analysis.line.lineHistory
import com.flappedear.betterdriver.analysis.review.reviewSession
import com.flappedear.betterdriver.analysis.summary.SessionProgress
import com.flappedear.betterdriver.analysis.summary.progressBestText
import com.flappedear.betterdriver.analysis.summary.readEarlierSessions
import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.RecorderEvent
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.recorder.SessionInfo
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.store.SessionState
import com.flappedear.betterdriver.recorder.store.StoredSession
import com.flappedear.betterdriver.timing.demo.SessionReplay
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The summary's card against earlier sessions (FBBD-122, FBBD-377), read by the shared core the same
 * on Android and iOS: only finished sessions before this one at its track, the session before in full.
 */
class EarlierSessionsTest {
    private val track = TrackJson.decode(demoAsset("jastrzab.track.json"))
    private val replay = demoAsset("jastrzab.replay")

    private fun data(id: String, start: Long): SessionData {
        val session = SessionReplay.read(replay, start, RateHz)
        val loopFixes = replay.lineSequence().last { it.isNotBlank() }
            .substringBefore(' ').toDouble().times(RateHz).toLong()
        val sets = (0 until loopFixes).map { SampleSet(it * MicrosPerSecond / RateHz, session.fix(it)) }
        val info = SessionInfo(start, channels = GnssChannels.ALL)
        return SessionData(
            id, info, SessionState.FINISHED, GnssChannels.ALL.associateBy { it.id }, sets, emptyList(), null, 0, 0,
        )
    }

    private fun stored(id: String, day: Long, state: SessionState = SessionState.FINISHED) =
        StoredSession(id, id, SessionInfo(StartUtcMillis + day * DayMillis), state)

    @Test
    fun onlyFinishedSessionsBeforeThisOneAtItsTrackAreRead() {
        // Newest first, as both stores list them.
        val list = listOf(
            stored("later", 5),
            stored("current", 3),
            stored("recording", 2, SessionState.RECORDING),
            stored("broken", 2),
            stored("before", 1),
            stored("first", 0),
        )
        val read = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val earlier = readEarlierSessions(
            list, "current", StartUtcMillis + 3 * DayMillis, track, listOf(track),
            read = { s, samples ->
                if (samples) read += s.id
                check(s.id != "broken") { "damaged" }
                data(s.id, s.info.startUtcMillis)
            },
            label = { "day ${(it - StartUtcMillis) / DayMillis}" },
            onError = { s, _ -> failed += s.id },
        )
        assertEquals(listOf("before", "first"), read)
        assertEquals(listOf("broken"), failed)
        assertEquals(listOf("day 1", "day 0"), earlier.sessions.map { it.label })
        assertFalse(earlier.limited)
        // Only the session before keeps its samples, for its corner times.
        assertNotNull(earlier.previous)
        assertTrue(earlier.sessions.all { it.laps.lapTraces.isEmpty() })

        val progress = assertNotNull(reviewSession(data("current", StartUtcMillis + 3 * DayMillis), listOf(track))
            .progress(earlier))
        assertEquals(2, progress.earlierSessions)
        assertEquals(0.0, progress.bestDeltaSeconds)
        assertEquals("day 1", progress.previousLabel)
        assertTrue(progress.changes.isNotEmpty())
        assertEquals("Best lap against your best here", progressBestText(progress))
    }

    @Test
    fun foreignTracksAndSessionCountsCannotHideTheOldestMatchingDrive() {
        val history = listOf(stored("current", 100)) + (1L..61L).map { stored("away" + it, it + 30) } +
            (1L..23L).map { stored("here" + it, it) }
        val sample = data("template", StartUtcMillis)
        val reads = mutableListOf<String>()
        val earlier = readEarlierSessions(
            history, "current", history.first().info.startUtcMillis, track, listOf(track),
            read = { s, samples ->
                if (samples) reads += s.id
                val id = if (s.id.startsWith("away")) "another" else track.id
                val event = RecorderEvent(0L, "track", "saved $id rev ${track.revision} Track")
                sample.copy(id = s.id, info = s.info, events = listOf(event))
            },
            label = { it.toString() },
        )
        assertEquals(23, earlier.sessions.size)
        assertEquals(history.takeLast(23).map { it.id }, reads)
        assertFalse(earlier.limited)
    }

    @Test
    fun lineHistoryIsLazyAndSeparatesCarSourceLayoutAndRevision() {
        val template = data("template", StartUtcMillis)
        val current = stored("current", 50)
        val car = stored("car", 1).copy(info = current.info.copy(carId = "other-profile"))
        val demo = stored("demo", 2).copy(info = current.info.copy(devices = listOf("Demo track")))
        val valid = (1L..23L).map { stored("drive" + it, it) }
        val drives = listOf(current, car, demo, stored("stale", 3)) + valid
        val samples = mutableListOf<String>()
        val headers = mutableListOf<String>()
        fun history(saved: List<Track>) = lineHistory(
            drives, current.id, track, saved,
            read = { s, full ->
                if (full) samples += s.id else headers += s.id
                val rev = if (s.id == "stale") track.revision + 1 else track.revision
                val event = RecorderEvent(0L, "track", "saved ${track.id} rev $rev Track")
                template.copy(id = s.id, info = s.info, events = listOf(event))
            },
            label = { it.toString() },
        )
        assertTrue(history(listOf(track.copy(layout = "another layout"))).none())
        assertTrue(samples.isEmpty())
        headers.clear()
        val sequence = history(listOf(track))
        assertTrue(headers.isEmpty())
        val iterator = sequence.iterator()
        assertEquals(valid.first().id, iterator.next().id)
        assertEquals(listOf(valid.first().id), samples)
        assertTrue(headers.size < valid.size)
        assertTrue(car.id !in headers && demo.id !in headers)
        assertEquals(valid.drop(1).map { it.id }, iterator.asSequence().map { it.id }.toList())
        assertEquals(valid.map { it.id }, samples)
    }

    @Test
    fun theBestLapIsWordedTheSameOnEveryPlatform() {
        assertEquals("First session at this track.", progressBestText(SessionProgress()))
        assertEquals(
            "No recent earlier session at this track.",
            progressBestText(SessionProgress(earlierLimited = true)),
        )
        assertEquals(
            "No counted lap in the earlier 2 sessions here.",
            progressBestText(SessionProgress(earlierSessions = 2)),
        )
        val quicker = SessionProgress(earlierSessions = 2, bestLapSeconds = 100.0, earlierBestSeconds = 101.0)
        assertEquals("New best lap here", progressBestText(quicker))
        assertEquals("New best of your last 2 sessions here", progressBestText(quicker.copy(earlierLimited = true)))
        assertEquals(
            "Best lap against your last 2 sessions here",
            progressBestText(quicker.copy(earlierLimited = true, bestLapSeconds = 102.0)),
        )
    }

    private companion object {
        const val StartUtcMillis = 1_790_000_000_000L
        const val DayMillis = 24 * 3_600_000L
        const val RateHz = 10
        const val MicrosPerSecond = 1_000_000L
    }
}
