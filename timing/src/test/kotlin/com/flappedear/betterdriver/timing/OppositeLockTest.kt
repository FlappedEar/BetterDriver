@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.timing

import com.flappedear.betterdriver.timing.steering.SteerSample
import com.flappedear.betterdriver.timing.steering.steeringPass
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OppositeLockTest {
    private fun trace(side: Double, lock: IntRange, reversal: Boolean = false) = List(25) { i ->
        val angle = when {
            i < 7 -> 70.0
            i < 11 -> 25.0
            i in lock -> -9.0
            else -> 0.0
        }
        val bend = if (reversal && i >= 16) -0.02 else 0.02
        SteerSample(i * 2.0, side * angle, side * bend, i * 50_000L)
    }

    @Test
    fun `both exits distinguish opposite lock from unwind noise and a chicane`() {
        for (side in listOf(1.0, -1.0)) {
            fun read(lock: IntRange, reversal: Boolean = false) =
                assertNotNull(steeringPass(trace(side, lock, reversal), side > 0))
            assertTrue(read(12..18).countersteer)
            assertFalse(read(12..18, reversal = true).countersteer)
            assertFalse(read(13..13).countersteer)
            assertFalse(read(IntRange.EMPTY).countersteer)
        }
    }

    @Test
    fun `an entry recovery before maximum lock counts but steering on the next straight does not`() {
        val early = trace(1.0, 12..15).mapIndexed { i, p -> if (i > 17) p.copy(wheelDeg = 95.0) else p }
        assertTrue(assertNotNull(steeringPass(early, true)).countersteer)
        val straight = trace(1.0, 18..22).mapIndexed { i, p -> if (i > 9) p.copy(bendPerMeter = 0.0) else p }
        assertFalse(assertNotNull(steeringPass(straight, true)).countersteer)
    }

    @Test
    fun `one held reading and a dropout do not establish duration`() {
        val samples = trace(1.0, 12..15)
        val held = samples.map { it.copy(wheelMicros = 600_000L) }
        assertFalse(assertNotNull(steeringPass(held, true)).countersteer)
        val gap = samples.mapIndexed { i, p ->
            if (i < 14) p else p.copy(tMicros = p.tMicros!! + 500_000L, wheelMicros = p.wheelMicros!! + 500_000L)
        }
        assertFalse(assertNotNull(steeringPass(gap, true)).countersteer)
    }
}
