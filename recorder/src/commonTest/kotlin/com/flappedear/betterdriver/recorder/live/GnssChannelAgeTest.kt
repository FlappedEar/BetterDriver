@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.recorder.live

import com.flappedear.betterdriver.recorder.ChannelValue
import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.SampleSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GnssChannelAgeTest {
    private var now = 0L
    private val tracker = LiveTracker("drive", 0, { now })

    private fun send(time: Long, speed: Double? = null, sats: Int? = null, position: Boolean = true) {
        now = maxOf(now, time)
        tracker.onSamples(SampleSet(time, buildList {
            if (position) {
                add(ChannelValue(GnssChannels.LAT.id, 52.4))
                add(ChannelValue(GnssChannels.LON.id, 16.8))
            }
            speed?.let { add(ChannelValue(GnssChannels.SPEED_KMH.id, it)) }
            sats?.let { add(ChannelValue(GnssChannels.SATS.id, it.toDouble())) }
        }))
    }

    @Test
    fun aMinuteOfPositionsCannotRefreshMissingSpeed() {
        send(0, 90.0, 12)
        for (i in 1..60) send(i * 1_000_000L, sats = 11)
        val live = tracker.snapshot()
        assertEquals(GnssState.Ok, live.gnss)
        assertEquals(11, live.sats)
        assertNull(live.speedKmh)
        send(now, speed = 0.0, position = false)
        assertEquals(0.0, tracker.snapshot().speedKmh)
    }

    @Test
    fun aLateReadingCannotReplaceNewerDataOrRefreshItsClock() {
        send(1_000_000, 36.0, 10)
        send(500_000, 72.0, 7)
        assertEquals(36.0, tracker.snapshot().speedKmh)
        assertEquals(10, tracker.snapshot().sats)
        send(4_000_001)
        assertNull(tracker.snapshot().speedKmh)
        assertNull(tracker.snapshot().sats)
        send(400_000, 90.0, 14)
        assertNull(tracker.snapshot().speedKmh)
        assertNull(tracker.snapshot().sats)
    }

    @Test
    fun theChannelsCanPauseAndRecoverIndependently() {
        send(0, 30.0, 9)
        for (i in 1..5) send(i * 1_000_000L, speed = 42.0)
        assertNull(tracker.snapshot().sats)
        assertEquals(42.0, tracker.snapshot().speedKmh)
        // The satellite message was received separately and is newer than the last satellite sample.
        send(4_900_000, sats = 13, position = false)
        assertEquals(13, tracker.snapshot().sats)
        assertEquals(42.0, tracker.snapshot().speedKmh)
    }

    @Test
    fun twoSlowerIntervalsAdaptTheLimitButASinglePauseDoesNot() {
        send(0, 36.0, 10)
        send(100_000, 36.0, 10)
        send(2_100_000, 45.0, 10)
        send(3_600_000, sats = 12)
        assertNull(tracker.snapshot().speedKmh)
        send(4_100_000, 54.0, 10)
        send(5_600_000, sats = 12)
        assertEquals(54.0, tracker.snapshot().speedKmh)
        send(7_100_001, sats = 11)
        assertNull(tracker.snapshot().speedKmh)
    }

    @Test
    fun aReceiverWithoutSpeedAndAHighRateOutage() {
        send(0, sats = 10)
        assertNull(tracker.snapshot().speedKmh)
        for (i in 1..10) send(i * 100_000L, speed = 36.0, sats = 10)
        for (i in 11..20) send(i * 100_000L, sats = 10)
        assertEquals(36.0, tracker.snapshot().speedKmh)
        now++
        assertNull(tracker.snapshot().speedKmh)
        assertEquals(10, tracker.snapshot().sats)
        send(now, speed = 54.0, position = false)
        assertEquals(54.0, tracker.snapshot().speedKmh)
    }
}
