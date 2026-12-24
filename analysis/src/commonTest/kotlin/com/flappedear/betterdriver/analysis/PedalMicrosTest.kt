@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.analysis

import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.driving.drivingStates
import com.flappedear.betterdriver.analysis.laps.LapSession
import com.flappedear.betterdriver.analysis.laps.LapSessionStatus
import com.flappedear.betterdriver.analysis.laps.TimedLap
import com.flappedear.betterdriver.analysis.learning.BrakeToThrottleGaps
import com.flappedear.betterdriver.analysis.learning.GapExcludedDataGap
import com.flappedear.betterdriver.analysis.learning.GapExcludedNoThrottle
import com.flappedear.betterdriver.analysis.learning.GapUnavailableNotMeasured
import com.flappedear.betterdriver.analysis.learning.brakeToThrottleGaps
import com.flappedear.betterdriver.analysis.learning.medianMicros
import com.flappedear.betterdriver.analysis.learning.microsOf
import com.flappedear.betterdriver.analysis.learning.secondsOf
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.ProjectedSample
import com.flappedear.betterdriver.analysis.segments.ApprovedSegments
import com.flappedear.betterdriver.analysis.segments.TrackSegment
import com.flappedear.betterdriver.analysis.segments.TrackSegmentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The time between the pedals in whole microseconds (FBBD-556), from recorded brake and throttle channels
 * to the gap: the same wherever in the session it is driven, and none where the pedals do not tell. One
 * lap of 12 s at 20 m/s through a corner from 100 to 200 m, a fix every 0.1 s and one at each change of
 * pedal; the brake is on from 4 s to [Release].
 */
class PedalMicrosTest {
    private data class Drive(
        /** The session's time at the lap's start. */
        val start: Long = 0,
        /** The throttle back on this long after the brake is off; negative: before it. */
        val gap: Long = 400_000,
        val withBrake: Boolean = true,
        val withThrottle: Boolean = true,
        /** Where in the lap a channel has no value, and where there is no position. */
        val noBrake: LongRange = LongRange.EMPTY,
        val noThrottle: LongRange = LongRange.EMPTY,
        val noFix: LongRange = LongRange.EMPTY,
        /** The throttle blipped while braking. */
        val blip: LongRange = LongRange.EMPTY,
    ) {
        private val times = ((0L..Lap step 100_000L) + listOf(Release, Release + gap)).distinct().sorted()

        private fun brake(t: Long) = when (t) {
            in noBrake -> Double.NaN
            in 4_000_000L until Release -> 60.0
            else -> 0.0
        }

        private fun throttle(t: Long) = when {
            t in noThrottle -> Double.NaN
            t in blip || t < 3_500_000L || t >= Release + gap -> 100.0
            else -> 0.0
        }

        private fun channel(name: String, value: (Long) -> Double): Pair<String, TelemetryChannel> {
            val at = DoubleArray(times.size) { (start + times[it]) / 1e6 }
            return name to TelemetryChannel(name, at, DoubleArray(times.size) { value(times[it]) }, "%")
        }

        fun gaps(): BrakeToThrottleGaps {
            val channels = listOfNotNull(
                channel("brake", ::brake).takeIf { withBrake }, channel("throttle", ::throttle).takeIf { withThrottle },
            ).toMap()
            val aliases = mapOf(Aliases.BRAKE to "brake", Aliases.THROTTLE to "throttle")
                .filterValues { it in channels }
            val fixes = times.filter { it !in noFix }.map { ProjectedSample((start + it) / 1e6, it / 50_000.0, true) }
            val trace = listOf(ProgressSegment(fixes.toMutableList()))
            val from = start / 1e6
            val lap = TimedLap(1, from, from + 12, 12.0)
            val corner = TrackSegment("c1", "Corner 1", TrackSegmentType.Corner, 100.0, 200.0)
            return brakeToThrottleGaps(
                SessionAnalysis(
                    LapSession(LapSessionStatus.Available, timedLaps = listOf(lap), fastestLapIndex = 0),
                    segments = ApprovedSegments(listOf(corner), "test"),
                    drivingStates = listOf(drivingStates(TelemetrySession(channels, aliases), trace, 240.0, null, 1)),
                ),
            )
        }

        /** The one pass's gap, and whether it is counted as one. */
        fun measured(): Pair<Long, Boolean> = gaps().corners.single().let { c ->
            c.passes.single().gapMicros to (c.passesWithGap == 1)
        }

        /** Why the pass gives no gap. */
        fun excluded(): String = gaps().corners.single().let { c ->
            assertTrue(c.passes.isEmpty(), "${c.passes}")
            c.excluded.single().reason
        }
    }

    @Test
    fun threeTenthsIsAGapWhereverInTheSessionItIsDriven() {
        for (start in Starts) {
            assertEquals(299_000L to false, Drive(start, gap = 299_000).measured(), "299 ms at $start")
            assertEquals(300_000L to true, Drive(start, gap = 300_000).measured(), "300 ms at $start")
            assertEquals(301_000L to true, Drive(start, gap = 301_000).measured(), "301 ms at $start")
        }
        // The starts tell: as a difference of seconds, 300 ms is under 0.3 s at some of them and not at others.
        val asSeconds = Starts.map { (it + Release + 300_000) / 1e6 - (it + Release) / 1e6 >= 0.3 }
        assertEquals(setOf(true, false), asSeconds.toSet())
    }

    @Test
    fun aRecordedTimeKeepsItsMicroseconds() {
        for (t in Starts + listOf(1L, 999_999L, 86_399_999_999L)) assertEquals(t, microsOf(secondsOf(t)))
        assertEquals(300_000L, microsOf(0.1 + 0.2))
        assertEquals(0L, medianMicros(emptyList()))
        assertEquals(300_000L, medianMicros(listOf(301_000L, 299_000L, 300_000L)))
        assertEquals(299_999L, medianMicros(listOf(300_000L, 299_999L)))
    }

    @Test
    fun withoutEitherPedalsChannelNothingIsMeasured() {
        for (d in listOf(Drive(withBrake = false), Drive(withThrottle = false))) {
            assertEquals(GapUnavailableNotMeasured, d.gaps().unavailableReason)
            assertTrue(d.gaps().corners.isEmpty())
        }
    }

    @Test
    fun aPedalThatGoesSilentGivesNoGap() {
        // The throttle never seen again after the brake, and the brake not seen to come off.
        assertEquals(GapExcludedNoThrottle, Drive(noThrottle = Release..Lap).excluded())
        assertEquals(GapExcludedNoThrottle, Drive(noBrake = 5_200_000L..Lap).excluded())
        assertEquals(GapExcludedDataGap, Drive(noBrake = 5_200_000L..5_700_000L).excluded())
    }

    @Test
    fun aShortHoleLeavesThePassOutOnlyWhereItDecides() {
        val hole = 5_600_000L..5_700_000L // Two fixes without the brake: 0.2 s unread.
        // 0.4 s, of which only 0.2 s was seen: a gap or not, nobody knows.
        assertEquals(GapExcludedDataGap, Drive(gap = 400_000, noBrake = hole).excluded())
        // 0.6 s with 0.4 s seen is a gap whatever happened in the hole; 0.2 s at most is none.
        assertEquals(600_000L to true, Drive(gap = 600_000, noBrake = hole).measured())
        assertEquals(200_000L to false, Drive(gap = 200_000, noBrake = 5_600_000L..5_600_000L).measured())
    }

    @Test
    fun aWaitForTheNextPositionIsNotReadAsOnePedal() {
        // No fix for 0.5 s off both pedals, and none for 0.5 s while the brake came off.
        assertEquals(GapExcludedDataGap, Drive(gap = 1_000_000, noFix = 5_550_000L..5_950_000L).excluded())
        assertEquals(GapExcludedDataGap, Drive(gap = 1_000_000, noFix = 5_150_000L..5_650_000L).excluded())
        // One fix lost is a usual thing.
        assertEquals(1_000_000L to true, Drive(gap = 1_000_000, noFix = 5_600_000L..5_600_000L).measured())
    }

    @Test
    fun overlappingPedalsLeaveNoGap() {
        for (start in Starts) {
            // The throttle on 0.3 s before the brake is off, and at the very same moment.
            assertEquals(0L to false, Drive(start, gap = -300_000).measured())
            assertEquals(0L to false, Drive(start, gap = 0).measured())
            // A blip while braking is not the way back to the throttle: the time runs from the brake's release.
            assertEquals(400_000L to true, Drive(start, blip = 4_800_000L..5_000_000L).measured())
        }
    }

    private companion object {
        const val Lap = 12_000_000L
        const val Release = 5_500_000L

        val Starts = listOf(
            0L, 1_100_000L, 8_700_000L, 61_040_000L, 123_456_789L, 599_960_001L, 3_599_999_999L, 7_265_333_333L,
        )
    }
}
