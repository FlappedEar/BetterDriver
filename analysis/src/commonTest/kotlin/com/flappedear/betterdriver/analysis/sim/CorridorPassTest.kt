@file:Suppress("MagicNumber") // Made-up drives along a made-up stretch.

package com.flappedear.betterdriver.analysis.sim

import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reading real drives onto a corridor's stations (FBBD-513). Synthetic samples only. */
class CorridorPassTest {
    private val rl = RightLeft
    private val line = DoubleArray(rl.corridor.size) { 2.0 * sin(it / 25.0) }

    /** Fixes at [hz] of a car on [line] at the model's speeds, from 40 m before the stretch, from [startSeconds]. */
    private fun samples(
        hz: Double = 20.0,
        startSeconds: Double = 100.0,
        drop: ClosedFloatingPointRange<Double>? = null,
    ): DrivenSamples {
        val path = rl.corridor.line(line)
        val profile = speedProfile(path, rl.shownCar, SpeedOptions(entryMps = 30.0))
        val t = mutableListOf<Double>()
        val x = mutableListOf<Double>()
        val y = mutableListOf<Double>()
        val v = mutableListOf<Double>()
        val h = path.heading[0]
        var now = -40.0 / 30.0
        while (now < profile.seconds + 0.5) {
            if (drop == null || now !in drop) {
                val i = profile.timesSeconds.indexOfLast { it <= now }
                when {
                    now < 0 -> { x += path.x[0] + now * 30.0 * cos(h); y += path.y[0] + now * 30.0 * sin(h); v += 30.0 }
                    i >= path.size - 1 -> {
                        val past = (now - profile.seconds) * profile.speedsMps.last()
                        val end = path.heading[path.size - 2]
                        x += path.x.last() + past * cos(end); y += path.y.last() + past * sin(end)
                        v += profile.speedsMps.last()
                    }
                    else -> {
                        val times = profile.timesSeconds
                        val share = (now - times[i]) / (times[i + 1] - times[i])
                        x += path.x[i] + (path.x[i + 1] - path.x[i]) * share
                        y += path.y[i] + (path.y[i + 1] - path.y[i]) * share
                        v += profile.speedsMps[i] + (profile.speedsMps[i + 1] - profile.speedsMps[i]) * share
                    }
                }
                t += startSeconds + now
            }
            now += 1 / hz
        }
        return DrivenSamples(t.toDoubleArray(), x.toDoubleArray(), y.toDoubleArray(), v.toDoubleArray())
    }

    @Test
    fun aDriveIsReadWhereItWasDriven() {
        val pass = corridorPasses(rl.corridor, samples()).single()
        val profile = speedProfile(rl.corridor.line(line), rl.shownCar, SpeedOptions(entryMps = 30.0))
        for (i in 0 until rl.corridor.size) {
            assertEquals(line[i], pass.offsets[i], 0.1, "offset at $i")
            assertEquals(profile.speedsMps[i], pass.speedsMps[i], 0.5, "speed at $i")
        }
        assertEquals(profile.seconds, pass.seconds(), 0.05)
        assertEquals(100.0, pass.timesSeconds[0], 0.05)
    }

    @Test
    fun aDriveWithAHoleInItIsNoPass() {
        assertTrue(corridorPasses(rl.corridor, samples(drop = 8.0..10.0)).isEmpty())
        // A hole shorter than the limit is read across.
        assertEquals(1, corridorPasses(rl.corridor, samples(drop = 8.0..8.5)).size)
    }

    @Test
    fun twoDrivesAreTwoPasses() {
        val first = samples()
        val second = samples(startSeconds = 300.0)
        val both = DrivenSamples(
            first.t + second.t, first.x + second.x, first.y + second.y, first.speedMps + second.speedMps,
        )
        val passes = corridorPasses(rl.corridor, both)
        assertEquals(2, passes.size)
        assertEquals(passes[0].seconds(), passes[1].seconds(), 1e-6)
    }
}
