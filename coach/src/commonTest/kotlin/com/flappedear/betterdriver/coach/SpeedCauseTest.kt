@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.gear.GearPull
import com.flappedear.betterdriver.timing.gear.Gearbox
import com.flappedear.betterdriver.timing.gear.PullPoint
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * On a straight too short for "10 kilometres an hour faster at the apex", the apex speed cue says what
 * to change for it (FBBD-502, Arek after the sim test on 1 Dec 2026: "more speed" alone is no cue; the
 * speed comes from the exit and the gear, "a może niższy bieg?").
 */
class SpeedCauseTest {
    private val corner =
        Corner(2, brakeAt = 100.0, apexAt = 160.0, entryKmh = 150.0, minKmh = 80.0, turn = Turn.Left, turnNumber = 7)

    // The FR-S's 2nd and 3rd: about 72 and 49 rpm per km/h.
    private val gearbox = Gearbox(
        "FR-S 6AT",
        listOf(
            GearPull(2, 260.0, listOf(PullPoint(20.0, 2.5, 50))),
            GearPull(3, 177.0, listOf(PullPoint(20.0, 1.7, 50))),
        ),
        maxRpm = 7200.0,
    )

    private val target = CornerPass(2, 1, 100.0, 160.0, 150.0, 80.0, 6_000_000, pickupAt = 170.0)

    /** The same brake point, 8 km/h slower at the apex and 0.2 s slower through the corner. */
    private val pass = target.copy(lap = 4, minKmh = 72.0, timeMicros = 6_200_000)

    private fun rpm(kmh: Double, gear: Int) = kmh / 3.6 * if (gear == 2) 260.0 else 177.0

    @Test
    fun `a lower gear when the faster pass was in one`() {
        val third = pass.copy(apexRpm = rpm(72.0, 3), pickupAt = 190.0)
        val second = target.copy(apexRpm = rpm(80.0, 2))
        assertEquals(2, targetGear(third, second, gearbox))
        // Before the throttle: the gear is what the car pulls with out of the corner.
        val cause = speedCause(third, second, corner, gearbox = gearbox)
        assertEquals(Advice.Gear(2), cause)
        assertEquals("Siódemka, dwójka", PolishPhrases.corner(corner, cause!!))
        assertEquals("Turn 7, second", Phrases.corner(corner, cause))
        // The same gear on both: no gear to ask for.
        assertNull(targetGear(third, target.copy(apexRpm = rpm(80.0, 3)), gearbox))
        // The line plan's gear first, when there is one.
        assertEquals(Advice.Gear(2), speedCause(third, target, corner, plannedGear = 2, gearbox = gearbox))
    }

    @Test
    fun `the throttle back on earlier with its metres`() {
        val late = pass.copy(pickupAt = 190.0)
        val cause = speedCause(late, target, corner)
        assertEquals(Advice.Throttle(20, afterApex = 10), cause)
        assertEquals("Siódemka, gaz 10 metrów za apeksem", PolishPhrases.corner(corner, cause!!))
        assertEquals("Siódemka, gaz wcześniej", PolishPhrases.corner(corner, cause.withPrecision(false)))
        // On the throttle sooner than the faster pass: not the reason.
        assertNull(speedCause(pass.copy(pickupAt = 150.0), target, corner))
    }

    @Test
    fun `only what the last pass still needs - FBBD-410`() {
        val third = pass.copy(apexRpm = rpm(72.0, 3), pickupAt = 190.0)
        val second = target.copy(apexRpm = rpm(80.0, 2))
        // The last pass was already in second and on the throttle in time: no gear, no throttle to ask for.
        val last = pass.copy(apexRpm = rpm(72.0, 2), pickupAt = 170.0)
        val keep = { a: Advice -> stillNeedsCause(a, last, second, corner, gearbox = gearbox) }
        assertNull(speedCause(third, second, corner, gearbox = gearbox, keep = keep))
        // Still in third but on the throttle in time: the gear only.
        val stillThird = last.copy(apexRpm = rpm(72.0, 3))
        val keepGear = { a: Advice -> stillNeedsCause(a, stillThird, second, corner, gearbox = gearbox) }
        assertEquals(Advice.Gear(2), speedCause(third, second, corner, gearbox = gearbox, keep = keepGear))
        // In second, still late on the throttle: the throttle.
        val lateOnly = last.copy(pickupAt = 190.0)
        val keepThrottle = { a: Advice -> stillNeedsCause(a, lateOnly, second, corner, gearbox = gearbox) }
        assertEquals(
            Advice.Throttle(20, afterApex = 10),
            speedCause(third, second, corner, gearbox = gearbox, keep = keepThrottle),
        )
    }

    @Test
    fun `nothing in the data - the braking that scrubbed the speed`() {
        assertNull(speedCause(pass, target, corner, gearbox = gearbox))
        val a = Advice.CarrySpeed(8, goalKmh = 80)
        val cue = Cue(1, 0, 4, CueKind.Corner, PolishPhrases.corner(corner, a), 2, a, pass, target, turn = 7)
        assertEquals("Siódemka, hamuj lżej", PolishPhrases.shortCorner(cue))
        assertEquals("Turn 7, brake less", Phrases.shortCorner(cue.copy(text = Phrases.corner(corner, a))))
        // No time lost: nothing to change.
        assertNull(speedCause(pass.copy(timeMicros = 6_000_000, pickupAt = 190.0), target, corner))
    }

    @Test
    fun `every short form is joined from pre-rendered clips and is shorter than the km per hour`() {
        val a = Advice.CarrySpeed(8, goalKmh = 80)
        for (book in listOf(Phrases, PolishPhrases)) {
            val full = book.corner(corner, a)
            val short = listOf(
                book.shortCorner(Cue(1, 0, 4, CueKind.Corner, full, 2, a, turn = 7))!!,
                book.corner(corner, Advice.Gear(2)),
                book.corner(corner, Advice.Throttle(20, afterApex = 10)),
                book.corner(corner, Advice.Throttle(20, precise = false)),
                book.corner(corner, Advice.Steer(SteerAdvice.OpenEarlier(10))),
            )
            for (s in short) {
                assertTrue(CueClips.covers(s, book), s)
                assertTrue(book.durationMicros(s) < book.durationMicros(full), s)
            }
        }
    }
}
