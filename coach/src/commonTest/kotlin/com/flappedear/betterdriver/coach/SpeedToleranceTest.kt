package com.flappedear.betterdriver.coach

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// FBBD-540: the live coach asks for apex speed by the same scaled threshold as the lap analysis.
class SpeedToleranceTest {
    private fun pass(seconds: Double, minKmh: Double) = CornerPass(
        corner = 3, lap = 1, brakeAt = 100.0, apexAt = 160.0, entryKmh = 180.0, minKmh = minKmh,
        timeMicros = (seconds * 1_000_000).toLong(),
    )

    @Test
    fun aSmallLossAsksFromTwoKmh() {
        val target = pass(7.0, 132.0)
        assertEquals(LiveSpeedFloorKmh, speedTolerance(pass(7.1, 129.5), target), 1e-9)
        // 2.5 km/h slower and 0.1 s lost: asked for now, not before (3 km/h).
        assertEquals(Advice.CarrySpeed(3, goalKmh = null), advise(pass(7.1, 129.5), target))
    }

    @Test
    fun aLargeLossKeepsTheFixedTolerance() {
        val target = pass(7.0, 132.0)
        assertEquals(SpeedToleranceKmh, speedTolerance(pass(7.6, 129.5), target), 1e-9)
        assertNull(advise(pass(7.6, 129.5), target))
    }
}
