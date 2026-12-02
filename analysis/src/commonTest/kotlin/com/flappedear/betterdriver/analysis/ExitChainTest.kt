@file:Suppress("MagicNumber") // Made-up passes through a made-up corner.

package com.flappedear.betterdriver.analysis

import com.flappedear.betterdriver.analysis.line.ChainLink
import com.flappedear.betterdriver.analysis.line.ChainRole
import com.flappedear.betterdriver.analysis.line.ChainStretchName
import com.flappedear.betterdriver.analysis.line.ExitChain
import com.flappedear.betterdriver.analysis.line.PlanAdvice
import com.flappedear.betterdriver.analysis.line.PlanCorner
import com.flappedear.betterdriver.analysis.line.PlanMark
import com.flappedear.betterdriver.analysis.line.PlanPass
import com.flappedear.betterdriver.analysis.line.PlanPoint
import com.flappedear.betterdriver.analysis.line.exitChain
import com.flappedear.betterdriver.analysis.line.typicalChain
import com.flappedear.betterdriver.feature.analysis.chainUi
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The chain of a slow exit (FBBD-518) on made-up passes through one corner: a 300 m window from
 * 1000 m, the corner from 1040 m to 1200 m, then the straight. Each pass comes at [Pass.inKmh],
 * brakes at [Pass.brake] down to [Pass.apexKmh] at [Pass.apex], is back on the throttle at
 * [Pass.throttle] and gains [Pass.pull] km/h a metre from there, metres from the window's start.
 */
class ExitChainTest {
    private data class Pass(
        val inKmh: Double = 120.0,
        val brake: Double = 30.0,
        val apexKmh: Double = 60.0,
        val apex: Double = 110.0,
        val throttle: Double = 115.0,
        val pull: Double = 0.30,
        val throttlePct: Double? = 100.0,
        val gear: Int? = null,
    ) {
        fun kmh(x: Double): Double = when {
            x <= brake -> inKmh
            x <= apex -> inKmh + (apexKmh - inKmh) * (x - brake) / (apex - brake)
            x <= throttle -> apexKmh
            else -> min(apexKmh + pull * (x - throttle), 200.0)
        }

        fun plan(): PlanPass {
            var t = 0.0
            val points = (0..150).map { i ->
                val x = i * 2.0
                if (i > 0) t += 2.0 / ((kmh(x) + kmh(x - 2.0)) / 2.0 / 3.6)
                PlanPoint(
                    Start + x, 0.0, 0.0, speedKmh = kmh(x), seconds = t,
                    throttlePct = throttlePct?.let { if (x >= throttle) it else 0.0 },
                )
            }
            fun mark(x: Double) = PlanMark(Start + x, 0.0, 0.0, kmh(x))
            return PlanPass(
                "s", "", 1, 100.0, t, brake = mark(brake), apex = mark(apex), throttle = mark(throttle),
                line = points, apexGear = gear,
            )
        }
    }

    private fun corner(yours: Pass, target: Pass, gain: Double? = null): PlanCorner {
        val a = yours.plan()
        val b = target.plan()
        return PlanCorner(
            null, "Corner 4", true, Start, Start + 300.0, gain ?: max(0.0, a.seconds - b.seconds), a, b, PlanAdvice(),
            cornerStartMeters = Start + 40.0, cornerEndMeters = Start + 200.0,
        )
    }

    private fun ExitChain.role(link: ChainLink) = assertNotNull(step(link), "$link").role

    @Test
    fun `braking earlier and slower at the apex starts at the braking and the exit and straight follow`() {
        val chain = assertNotNull(exitChain(corner(Pass(brake = 15.0, apexKmh = 56.0), Pass())))
        assertEquals(ChainLink.Brake, chain.origin)
        assertEquals(ChainRole.Origin, chain.role(ChainLink.Brake))
        assertEquals(ChainRole.Follows, chain.role(ChainLink.Apex))
        assertEquals(ChainRole.Same, chain.role(ChainLink.Throttle))
        assertEquals(ChainRole.Follows, chain.role(ChainLink.Exit))
        assertEquals(ChainRole.Follows, chain.role(ChainLink.Straight))
        assertEquals(-15.0, chain.step(ChainLink.Brake)!!.meters!!, 0.5)
        assertEquals(-4.0, chain.step(ChainLink.Apex)!!.kmh!!, 0.1)
        assertTrue(chain.slowExit)
        // Behind from before the apex, all the way to the corner's end.
        assertTrue(chain.fallsBehindMeters!! > 90.0, "${chain.fallsBehindMeters}")
        // The stretches add up to the corner's time to find.
        assertEquals(chain.gainSeconds, chain.stretches.sumOf { it.seconds }, 0.01)
        assertTrue(chain.stretches.first { it.name == ChainStretchName.Entry }.seconds > 0.0)
    }

    @Test
    fun `in faster and on the throttle later starts at the slowest point the throttle follows`() {
        val chain = assertNotNull(exitChain(corner(Pass(apexKmh = 63.0, throttle = 135.0), Pass())))
        assertEquals(ChainLink.Apex, chain.origin)
        assertEquals(3.0, chain.step(ChainLink.Apex)!!.kmh!!, 0.1)
        assertEquals(ChainRole.Follows, chain.role(ChainLink.Throttle))
        assertEquals(20.0, chain.step(ChainLink.Throttle)!!.meters!!, 0.5)
        assertEquals(ChainRole.Follows, chain.role(ChainLink.Exit))
    }

    @Test
    fun `the same entry and the throttle later starts at the throttle`() {
        val chain = assertNotNull(exitChain(corner(Pass(throttle = 135.0), Pass())))
        assertEquals(ChainLink.Throttle, chain.origin)
        assertEquals(ChainRole.Same, chain.role(ChainLink.Brake))
        assertEquals(ChainRole.Same, chain.role(ChainLink.Apex))
        assertEquals(ChainRole.Follows, chain.role(ChainLink.Exit))
        assertTrue(chain.stretches.first { it.name == ChainStretchName.Exit }.seconds > 0.0)
        assertEquals(0.0, chain.stretches.first { it.name == ChainStretchName.Entry }.seconds, 0.01)
    }

    @Test
    fun `back on the throttle no later and still slower out names the exit not the pedals`() {
        val chain = assertNotNull(exitChain(corner(Pass(throttle = 105.0, pull = 0.22), Pass())))
        assertEquals(ChainLink.Exit, chain.origin)
        assertEquals(ChainRole.Same, chain.role(ChainLink.Throttle))
        assertTrue(chain.step(ChainLink.Throttle)!!.meters!! < 0.0)
    }

    @Test
    fun `a higher gear with the same pedals starts at the gear`() {
        val chain = assertNotNull(exitChain(corner(Pass(pull = 0.22, gear = 3), Pass(gear = 2))))
        assertEquals(ChainLink.Gear, chain.origin)
        assertEquals(3, chain.step(ChainLink.Gear)!!.gear)
        assertEquals(2, chain.step(ChainLink.Gear)!!.targetGear)
        // The slower exit follows from the gear, and is still a slow exit.
        assertEquals(ChainRole.Follows, chain.role(ChainLink.Exit))
        assertTrue(chain.slowExit)
    }

    @Test
    fun `a pass missing its first points still lines up with the target`() {
        val c = corner(Pass(throttle = 135.0), Pass())
        val late = c.reference.copy(line = c.reference.line.filter { it.progressMeters >= Start + 10.0 })
        val chain = assertNotNull(exitChain(c.copy(reference = late)))
        assertEquals(0.0, chain.step(ChainLink.Brake)!!.meters!!, 0.5)
        assertEquals(20.0, chain.step(ChainLink.Throttle)!!.meters!!, 0.5)
        assertEquals(ChainLink.Throttle, chain.origin)
    }

    @Test
    fun `a window without a straight of its own counts its last metres with the exit`() {
        val c = corner(Pass(throttle = 135.0), Pass()).copy(cornerEndMeters = Start + 290.0)
        val chain = assertNotNull(exitChain(c))
        assertNull(chain.step(ChainLink.Straight))
        assertEquals(chain.gainSeconds, chain.stretches.sumOf { it.seconds }, 0.01)
    }

    @Test
    fun `braking early with an exit as fast as the targets keeps the loss in the braking`() {
        val chain = assertNotNull(exitChain(corner(Pass(brake = 10.0), Pass())))
        assertEquals(ChainLink.Brake, chain.origin)
        assertTrue(!chain.slowExit)
        assertEquals(ChainRole.Same, chain.role(ChainLink.Exit))
        assertNull(chain.fallsBehindMeters)
    }

    @Test
    fun `a link without its data is left out and no time to find gives no chain`() {
        val noPedal = corner(Pass(throttle = 135.0, throttlePct = null), Pass(throttlePct = null))
        val chain = assertNotNull(exitChain(noPedal))
        assertNull(chain.step(ChainLink.Wheel))
        assertNull(chain.step(ChainLink.Gear))
        assertNull(chain.step(ChainLink.Throttle)!!.fullThrottleMeters)
        assertNull(exitChain(corner(Pass(), Pass(), gain = 0.0)))
    }

    @Test
    fun `points read from the laps start after the start and finish line are not the pass`() {
        val yours = Pass(throttle = 135.0).plan()
        // From 250 m on the lap ended: its points come from the start of the lap, earlier in time.
        val wrapped = yours.copy(
            line = yours.line.map {
                if (it.progressMeters > Start + 250.0) it.copy(seconds = it.seconds!! - 90.0, speedKmh = 20.0) else it
            },
        )
        val c = corner(Pass(throttle = 135.0), Pass()).copy(reference = wrapped)
        val chain = assertNotNull(exitChain(c))
        // The straight is read up to 250 m, not at the slow points after it.
        assertTrue(chain.step(ChainLink.Straight)!!.kmh!! > -15.0, "${chain.step(ChainLink.Straight)}")
    }

    @Test
    fun `the typical lap is read against the target and a typical lap as quick gives no chain`() {
        val best = Pass().plan()
        val c = corner(Pass(), Pass(), gain = 0.0)
        val typical = Pass(throttle = 135.0).plan()
        val chain = assertNotNull(typicalChain(c.copy(typical = typical, confirming = Pass(throttle = 112.0).plan())))
        // Nothing to find on the best lap: the typical lap is read against the pass driven twice.
        assertEquals(ChainLink.Throttle, chain.origin)
        assertEquals(23.0, chain.step(ChainLink.Throttle)!!.meters!!, 0.5)
        assertEquals(typical.seconds - Pass(throttle = 112.0).plan().seconds, chain.gainSeconds, 1e-9)
        assertTrue(chain.speeds.yours.size > 100 && chain.speeds.target.size > 100)
        assertEquals(200.0, chain.speeds.cornerEndMeters!!, 0.5)
        assertNull(typicalChain(c))
        assertNull(typicalChain(c.copy(typical = best)))
    }

    @Test
    fun `the card says each step in numbers and where the time starts`() {
        val ui = chainUi(assertNotNull(exitChain(corner(Pass(brake = 15.0, apexKmh = 56.0), Pass()))))
        val steps = ui.steps.associate { it.title to it }
        assertEquals("15 m earlier", steps.getValue("Brake").value)
        assertEquals(ChainRole.Origin, steps.getValue("Brake").role)
        assertEquals("4.0 km/h slower · same place", steps.getValue("Slowest point").value)
        assertEquals("as target", steps.getValue("Throttle").value)
        assertEquals(ChainRole.Follows, steps.getValue("Corner exit").role)
        assertNull(ui.note)
        assertEquals(listOf("Braking in", "Exit", "Straight"), ui.stretches.map { it.title })

        val pedals = chainUi(assertNotNull(exitChain(corner(Pass(throttle = 105.0, pull = 0.22), Pass()))))
        assertTrue(pedals.steps.single { it.title == "Throttle" }.value.startsWith("10 m earlier · full"))
        assertTrue(pedals.note!!.contains("not the pedals"))

        val gear = chainUi(assertNotNull(exitChain(corner(Pass(pull = 0.22, gear = 3), Pass(gear = 2)))))
        assertEquals("3rd, target 2nd", gear.steps.single { it.title == "Gear" }.value)
    }

    private companion object {
        const val Start = 1000.0
    }
}
