@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.ChannelDef
import com.flappedear.betterdriver.recorder.ChannelValue
import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.RecorderEvent
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.recorder.SessionInfo
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.store.SessionState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The time between the pedals (FBBD-556) from a whole recorded session: its samples, the track's line, the
 * lap analysis and the coach's events, as both apps read it. Four laps of [SimCircuit] that roll into the
 * third bend for a known distance at its slowest speed between the brake and the throttle.
 */
class PedalGapSessionTest {
    private val sim = SimCircuit()
    private val track = sim.track()
    private val bend = 2
    private val rolls = listOf(25.0, 2.0, 25.0, 12.0)
    private val paces = rolls.map { m -> SimCircuit.Pace(earlierM = List(4) { if (it == bend) m else 0.0 }) }
    private val drive = sim.drive(paces)
    private val brake = ChannelDef(500, "obd_brake", "%", "can")
    private val throttle = ChannelDef(501, "obd_throttle", "%", "can")

    /** Seconds rolled on lap [i]: the metres at the bend's slowest speed. */
    private fun rolled(i: Int) = rolls[i] / (sim.minKmh[bend] / 3.6)

    /** Brake and throttle [s] metres after the first crossing: slowing, holding the speed, or neither. */
    private fun pedals(s: Double): Pair<Double, Double> {
        val pace = paces[(maxOf(s, 0.0) / sim.length).toInt().coerceIn(0, paces.size - 1)]
        val now = sim.speed(s, pace)
        val next = sim.speed(s + 0.2, pace)
        return when {
            next < now - 1e-6 -> 60.0 to 0.0
            abs(next - now) <= 1e-6 && now < SimCircuit.TopKmh / 3.6 - 0.01 -> 0.0 to 0.0
            else -> 0.0 to 100.0
        }
    }

    private fun session(events: List<RecorderEvent>, withPedals: Boolean): SessionData {
        val sets = drive.fixes.mapIndexed { i, f ->
            val (b, t) = pedals(drive.distance[i])
            val position = listOf(
                ChannelValue(GnssChannels.LAT.id, f.lat), ChannelValue(GnssChannels.LON.id, f.lon),
                ChannelValue(GnssChannels.SPEED_KMH.id, assertNotNull(f.speedKmh)),
            )
            val feet = listOf(ChannelValue(brake.id, b), ChannelValue(throttle.id, t))
            SampleSet(f.tMicros, if (withPedals) position + feet else position)
        }
        val channels = GnssChannels.ALL + if (withPedals) listOf(brake, throttle) else emptyList()
        val info = SessionInfo(1_790_000_000_000L, track = track.id, channels = channels)
        return SessionData(
            "s", info, SessionState.FINISHED, channels.associateBy { it.id }, sets, events, null, 0, 0,
        )
    }

    /** When the car was [s] metres into lap [i], on the session's clock. */
    private fun at(i: Int, s: Double): Long =
        drive.fixes[drive.distance.indexOfFirst { it >= i * sim.length + s }].tMicros

    /** The exercise's cue before the bend on lap [i], and its result once the coach's window over it ended. */
    private fun events(i: Int): List<RecorderEvent> {
        val apex = sim.apexes[bend]
        val start = at(i, apex - 200)
        val end = at(i, apex + ExitMeters)
        val before = CornerPass(3, i + 1, apex - 80, apex, 150.0, 85.0, end - start + 100_000)
        val after = before.copy(lap = i + 2, timeMicros = end - start, apexMicros = at(i, apex) - start)
        val cue = Cue(i + 1, start, i + 2, CueKind.Corner, "Turn 3", 3, Advice.BrakeToThrottle(), before)
        val result = CueResult(end, cue, after, false, 100_000, Confidence.HIGH)
        return listOf(
            RecorderEvent(cue.tMicros, CoachEvents.CUE, CoachEvents.cueText(cue)),
            RecorderEvent(result.tMicros, CoachEvents.RESULT, CoachEvents.resultText(result)),
        )
    }

    private fun review(withPedals: Boolean): CueReview {
        val events = events(1) + events(3)
        return CueReview.of(events).measured("s", { listOf(track) }) { session(events, withPedals) }
    }

    @Test
    fun aRecordedDriveGivesEachPassItsOwnSeconds() {
        val (closed, rolling) = review(withPedals = true).cues.map { assertNotNull(it.pedals, "${it.cue}") }
        // A fix every 0.04 s: each end of the gap is read at one.
        assertEquals(rolled(1), closed.seconds, 0.06)
        assertEquals(rolled(0), assertNotNull(closed.beforeSeconds), 0.06)
        assertEquals(rolled(3), rolling.seconds, 0.06)
        assertEquals(rolled(2), assertNotNull(rolling.beforeSeconds), 0.06)
        assertEquals(listOf(Move.Done, Move.NotDone), listOf(closed.move, rolling.move))
        assertEquals("2 cues · 1 of 2 done · 2 of 2 corners faster", review(withPedals = true).summary)
    }

    @Test
    fun withoutThePedalsInTheRecordingThereIsNoData() {
        val review = review(withPedals = false)
        assertTrue(review.cues.size == 2 && review.cues.all { it.pedals == null && it.move == Move.NoData })
        assertEquals("2 cues · 2 of 2 corners faster", review.summary)
        assertNull(review.cues.first().problemText())
    }
}
