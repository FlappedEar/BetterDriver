@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.timing

import com.flappedear.betterdriver.recorder.ChannelValue
import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.PhoneFix
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.recorder.phoneFixSet
import com.flappedear.betterdriver.recorder.fake.FakeGnss
import com.flappedear.betterdriver.timing.circuits.Circuit
import com.flappedear.betterdriver.timing.circuits.CircuitList
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.live.SessionTiming
import com.flappedear.betterdriver.timing.live.lapLineText
import com.flappedear.betterdriver.timing.live.placeName
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackDetection
import com.flappedear.betterdriver.timing.track.TrackLine
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Track detection at session start feeding live timing (FBBD-55, FBBD-12). */
class SessionTimingTest {
    private val gnss = FakeGnss()
    private val center = GeoPoint(gnss.centerLat, gnss.centerLon)
    private val gate = gnss.startFinish
    private val lined = Track(
        id = "ring", name = "Fake ring", center = center,
        startFinish = TrackLine(GeoPoint(gate.lat1, gate.lon1), GeoPoint(gate.lat2, gate.lon2)),
    )
    private val circuits = CircuitList(1, "test", listOf(Circuit("Q1", "Ring circuit", "PL", center)))

    /** Three and a half laps of 40 s at 25 Hz. */
    private fun drive(timing: SessionTiming) {
        for (n in 0L..(25 * 140)) timing.onSamples(SampleSet(n * 40_000, gnss.fix(n)))
    }

    @Test
    fun `a saved track with lines is timed`() {
        val detected = mutableListOf<TrackDetection>()
        var reads = 0
        val timing = SessionTiming({ reads++; listOf(lined) }, circuits) { detected += it }
        drive(timing)
        assertEquals(1, reads, "tracks are read once, at the first fix")
        val d = assertIs<TrackDetection.Saved>(detected.single())
        assertEquals("Fake ring", d.placeName)
        val state = assertNotNull(timing.state)
        assertEquals(40_000L, state.bestMillis)
        assertEquals(40_000L, state.lastMillis)
    }

    @Test
    fun `each lap is reported with the predicted lap time shown before its line`() {
        val lines = mutableListOf<String>()
        val timing = SessionTiming({ listOf(lined) }, circuits, onLap = { lap, predicted ->
            lines += lapLineText(lap, predicted)
        })
        drive(timing)
        val timed = lines.filter { "kind=Timed" in it }
        assertEquals(3, timed.size, lines.toString())
        // The first timed lap has no best lap to predict from; the next ones, at the same pace, predict it.
        assertEquals("time_ms=40000 predicted_ms=none", timed.first().substringAfter("kind=Timed "))
        for (line in timed.drop(1)) {
            val predicted = line.substringAfter("predicted_ms=").toLong()
            assertTrue(abs(predicted - 40_000) <= 40, line)
        }
    }

    @Test
    fun `a saved track without lines is named, and timed once the ring gets a provisional line`() {
        val timing = SessionTiming({ listOf(lined.copy(startFinish = null)) }, circuits)
        drive(timing)
        assertIs<TrackDetection.Saved>(timing.detection)
        // The ring is a loop driven 3.5 times (FBBD-335): the line goes on it, and the saved track keeps its id.
        assertEquals("ring", timing.provisional?.id)
        val state = assertNotNull(timing.state)
        assertTrue(abs(40_000L - assertNotNull(state.bestMillis)) <= 50, state.toString())
    }

    @Test
    fun `with no saved track the directory names the place`() {
        val timing = SessionTiming({ emptyList() }, circuits)
        // One lap: not yet a loop driven again, so no line and no timing.
        for (n in 0L..(25 * 40)) timing.onSamples(SampleSet(n * 40_000, gnss.fix(n)))
        assertEquals("Ring circuit", timing.detection?.placeName)
        assertNull(timing.provisional)
        assertNull(timing.state)
        // Laps after it get a provisional line named after the circuit (FBBD-335).
        for (n in (25L * 40 + 1)..(25 * 140)) timing.onSamples(SampleSet(n * 40_000, gnss.fix(n)))
        assertEquals("Ring circuit", timing.provisional?.name)
        assertNotNull(timing.state)
    }

    @Test
    fun `waits for a real position`() {
        val timing = SessionTiming({ listOf(lined) }, circuits)
        timing.onSamples(SampleSet(0, listOf(ChannelValue(GnssChannels.SATS.id, 3.0))))
        timing.onSamples(
            SampleSet(1, listOf(ChannelValue(GnssChannels.LAT.id, 0.0), ChannelValue(GnssChannels.LON.id, 0.0))),
        )
        assertNull(timing.detection)
        timing.onSamples(SampleSet(2, gnss.fix(0)))
        assertNull(timing.detection)
        timing.onSamples(SampleSet(40_002, gnss.fix(1)))
        assertNull(timing.detection)
        timing.onSamples(SampleSet(80_002, gnss.fix(2)))
        assertIs<TrackDetection.Saved>(timing.detection)
    }

    private fun position(t: Long, lat: Double, lon: Double = 16.8) =
        phoneFixSet(t, PhoneFix(lat, lon, 1_796_200_000_000L + t / 1_000, accuracyM = 2.0))

    private fun north(id: String, lat: Double) = Track(
        id, id, GeoPoint(lat, 16.8), startFinish = TrackLine.across(GeoPoint(lat, 16.8), 0.0),
    )

    @Test
    fun aSingleFixAtAnotherTrackDoesNotLockTheSession() {
        val a = north("a", 52.401)
        val b = north("b", 52.400)
        for (old in listOf(-1L, 250_000L)) {
            val timing = SessionTiming({ listOf(a, b) }, CircuitList.Empty)
            timing.onSamples(position(old, a.center.lat))
            assertNull(timing.detection)
            repeat(30) { n -> timing.onSamples(position(500_000L + n * 100_000L, 52.3999 + n * 0.00001)) }
            assertEquals("b", assertIs<TrackDetection.Saved>(timing.detection).track.id)
        }
    }

    @Test
    fun sharingTheStartNeedsADistinguishingLine() {
        val a = north("a", 52.4).copy(sectorLines = listOf(north("s1", 52.4004).startFinish!!))
        val b = a.copy(id = "b", sectorLines = listOf(north("s2", 52.4002).startFinish!!))
        for (order in listOf(listOf(a, b), listOf(b, a))) {
            val timing = SessionTiming({ order }, CircuitList.Empty)
            repeat(5) { n -> timing.onSamples(position(n * 200_000L, 52.39990 + n * 0.00005)) }
            assertNull(timing.detection)
            timing.onSamples(position(1_000_000, 52.40016))
            timing.onSamples(position(1_200_000, 52.40021))
            assertEquals("b", assertIs<TrackDetection.Saved>(timing.detection).track.id)
            assertEquals((0..5).map { it * 200_000L }, timing.takeApproach().map { it.tMicros })
            assertTrue(timing.takeApproach().isEmpty())
        }
    }

    @Test
    fun aSectorInTheFirstThreePositionsCountsOnlyAfterTheSharedStart() {
        val a = north("a", 52.4).copy(sectorLines = listOf(north("before", 52.39996).startFinish!!))
        val b = a.copy(id = "b", sectorLines = listOf(north("after", 52.40005).startFinish!!))
        for (middle in listOf(52.40002, 52.40007)) {
            val timing = SessionTiming({ listOf(a, b) }, CircuitList.Empty)
            timing.onSamples(position(0, 52.3999))
            timing.onSamples(position(500_000, middle))
            assertNull(timing.detection)
            timing.onSamples(position(1_000_000, 52.4001))
            assertEquals("b", assertIs<TrackDetection.Saved>(timing.detection).track.id)
        }
    }

    @Test
    fun reversedOldOrDiscontinuousPositionsCannotConfirmACrossing() {
        val timing = SessionTiming({ listOf(north("a", 52.4)) }, CircuitList.Empty)
        timing.onSamples(position(0, 52.4001))
        timing.onSamples(position(500_000, 52.3999))
        timing.onSamples(position(400_000, 52.4001))
        timing.onSamples(position(900_000, 52.3999))
        assertNull(timing.detection)
        timing.onSamples(position(6_000_000, 52.4001))
        timing.onSamples(position(6_500_000, 52.4002))
        timing.onSamples(position(7_000_000, 52.4003))
        assertNull(timing.detection)
    }

    @Test
    fun `no-fix samples during the outing do not count`() {
        val timing = SessionTiming({ listOf(lined) }, circuits)
        val noFix = listOf(ChannelValue(GnssChannels.LAT.id, 0.0), ChannelValue(GnssChannels.LON.id, 0.0))
        for (n in 0L..(25 * 140)) {
            // A dropout every 2 s: the jumps to 0, 0 and back must not cross the line.
            timing.onSamples(SampleSet(n * 40_000, if (n % 50 == 25L) noFix else gnss.fix(n)))
        }
        val state = assertNotNull(timing.state)
        assertEquals(40_000L, state.bestMillis)
        assertEquals(40_000L, state.lastMillis)
    }
}
