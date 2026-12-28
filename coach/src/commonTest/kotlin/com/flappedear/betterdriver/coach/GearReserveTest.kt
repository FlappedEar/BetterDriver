@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.gear.GearPull
import com.flappedear.betterdriver.timing.gear.Gearbox
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FBBD-548. Synthetic ratios, independent of the gearbox of any particular car. */
class GearReserveTest {
    private val box = Gearbox(
        "probe", listOf(GearPull(2, 290.0, emptyList()), GearPull(3, 200.0, emptyList())), 7450.0,
    )
    private val before = CornerPass(2, 4, 480.0, 560.0, 152.0, 86.4, 8_800_000, pickupAt = 584.0, apexRpm = 4800.0)
    private val target = before.copy(minKmh = 90.0, apexRpm = 7250.0, timeMicros = 8_200_000L)
    private val corner = Corner(2, 480.0, 560.0, 152.0, 90.0, Turn.Right)

    @Test
    fun shortCueRespectsGearReserve() {
        assertTrue(advise(before, target, corner) is Advice.CarrySpeed)
        assertFalse(box.hasRoom(2, before.minKmh / 3.6))
        assertNull(gearChange(before, 2, box))
        val short = speedCause(before, target, corner, 2, box) {
            stillNeedsCause(it, before, target, corner, 2, box)
        }
        assertFalse(short is Advice.Gear, "short=$short")
        assertNull(targetGear(before, target, box))
        assertFalse(stillNeedsCause(Advice.Gear(2), before, target, corner, 2, box))
    }

    @Test
    fun theSameInclusiveLimitAppliesWithAndWithoutAPlan() {
        // At 20 m/s the lower gear gives exactly 5960 rpm (80% of 7450).
        val gears = box.copy(gears = listOf(GearPull(2, 298.0, emptyList()), GearPull(3, 200.0, emptyList())))
        val faster = target.copy(minKmh = 82.8, apexRpm = 6854.0)
        for (speed in listOf(19.999, 20.0, 20.001)) {
            val pass = before.copy(minKmh = speed * 3.6, apexRpm = speed * 200.0)
            val expected = if (speed <= 20.0) 2 else null
            assertEquals(expected, gearChange(pass, 2, gears))
            assertEquals(expected, targetGear(pass, faster, gears))
            assertEquals(expected?.let { Advice.Gear(it) }, speedCause(pass, faster, corner, gearbox = gears))
        }
    }

    @Test
    fun noInferredGearWithoutBothReliableReadings() {
        val safe = before.copy(minKmh = 72.0, apexRpm = 4000.0)
        assertEquals(2, targetGear(safe, target, box))
        assertNull(targetGear(safe.copy(apexRpm = null), target, box))
        assertNull(targetGear(safe, target.copy(apexRpm = null), box))
        // Between the measured ratios, e.g. mid-shift.
        assertNull(targetGear(safe.copy(apexRpm = 5000.0), target, box))
        assertNull(targetGear(safe, target.copy(apexRpm = 6000.0), box))
        assertNull(targetGear(safe, target, null))
    }

    @Test
    fun theLastPassMustHaveRoomForTheExactGearSpoken() {
        val safe = before.copy(minKmh = 72.0, apexRpm = 4000.0)
        assertEquals(Advice.Gear(2), speedCause(safe, target, corner, 2, box))
        val last = before.copy(apexRpm = 3600.0)
        val four = box.copy(gears = box.gears + GearPull(4, 150.0, emptyList()))
        assertEquals(3, gearChange(last, 3, four))
        assertFalse(stillNeedsCause(Advice.Gear(2), last, target, corner, 3, four))
        val cause = speedCause(safe.copy(pickupAt = 606.0), target, corner, 3, four) {
            stillNeedsCause(it, last.copy(pickupAt = 606.0), target, corner, 3, four)
        }
        assertTrue(cause is Advice.Throttle)
    }
}
