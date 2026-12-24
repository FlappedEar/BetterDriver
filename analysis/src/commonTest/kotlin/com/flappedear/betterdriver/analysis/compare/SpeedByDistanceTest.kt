package com.flappedear.betterdriver.analysis.compare

import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.progress.ProgressSegment
import com.flappedear.betterdriver.analysis.progress.ProjectedSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpeedByDistanceTest {
    @Test
    fun missingSpeedSplitsTheChartBeforeDownsampling() {
        val t = DoubleArray(3000) { it * 0.04 }
        val values = DoubleArray(t.size) { 100.0 }.also { it[751] = Double.NaN }
        val channel = TelemetryChannel(Aliases.SPEED, t, values, "km/h")
        val session = TelemetrySession(mapOf(Aliases.SPEED to channel), emptyMap())
        val trace = listOf(ProgressSegment(MutableList(t.size) { ProjectedSample(t[it], it.toDouble(), true) }))
        val full = speedByDistance(session, trace, 3000)
        val thin = speedByDistance(session, trace)
        check(full.size == 2 && thin.size == full.size) { "full=${full.size}, thin=${thin.size}" }
    }

    private fun session(count: Int): TelemetrySession {
        val times = DoubleArray(count) { it.toDouble() }
        val speed = TelemetryChannel(Aliases.SPEED, times, DoubleArray(count) { it + 1.0 })
        return TelemetrySession(mapOf(Aliases.SPEED to speed), emptyMap())
    }

    private fun segment(start: Int, end: Int, invalid: Set<Int> = emptySet()) =
        ProgressSegment((start..end).mapTo(mutableListOf()) {
            ProjectedSample(it.toDouble(), it.toDouble(), it !in invalid)
        })

    @Test
    fun everyGapAndCompositeJoinKeepsBothEndpointsEvenWithALowBudget() {
        val pieces = listOf(segment(0, 40, setOf(7, 9, 10)), segment(41, 99))
        val expected = listOf(0.0 to 6.0, 8.0 to 8.0, 11.0 to 40.0, 41.0 to 99.0)
        for (limit in listOf(1, 7, 8, 17, 40, 100)) {
            val runs = speedByDistance(session(100), pieces, limit)
            assertEquals(expected, runs.map { it.first().distanceMeters to it.last().distanceMeters })
            assertEquals(limit.coerceIn(7, 97), runs.sumOf { it.size })
            assertTrue(runs.flatten().all { it.value == it.distanceMeters + 1 })
        }
    }

    @Test
    fun aDropoutBetweenProjectedSamplesAlsoSplitsTheLine() {
        val speed = TelemetryChannel(
            Aliases.SPEED, doubleArrayOf(0.0, 0.5, 1.0, 1.5, 2.0, 4.0, 4.5, 5.0),
            doubleArrayOf(1.0, Double.NaN, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0),
        )
        val session = TelemetrySession(mapOf(Aliases.SPEED to speed), emptyMap())
        val samples = listOf(0, 1, 2, 4, 5).map { ProjectedSample(it.toDouble(), it.toDouble(), true) }
        val trace = ProgressSegment(samples.toMutableList())
        val runs = speedByDistance(session, listOf(trace))
        assertEquals(listOf(1, 2, 2), runs.map { it.size })
    }

    @Test
    fun emptySpeedOrProjectionGivesNoLine() {
        val trace = listOf(segment(0, 3))
        assertTrue(speedByDistance(session(0), trace).isEmpty())
        assertTrue(speedByDistance(TelemetrySession(emptyMap(), emptyMap()), trace).isEmpty())
        assertTrue(speedByDistance(session(4), emptyList()).isEmpty())
    }
}
