@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.steering.SteerAdvice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every number in a corner cue is said with its unit, and the brake point only when the driver can
 * see what it is counted to (FBBD-502, Arek after the sim test on 1 Dec 2026: "Szóstka, hamuj na 340,
 * 25 wcześniej" was counted to an apex he could not see, and no number said what it was).
 */
class CueUnitsTest {
    /** A corner as a track without identity has it (Silesia Ring without names, Virtual BetterDriver): no start. */
    private val bare = Corner(6, 100.0, 340.0, 150.0, 60.0, Turn.Right)
    private val target =
        CornerPass(6, 1, brakeAt = 100.0, apexAt = 340.0, entryKmh = 150.0, minKmh = 62.0, timeMicros = 5_000_000)

    private fun pass(brakeAt: Double = 100.0, minKmh: Double = 62.0) =
        target.copy(lap = 4, timeMicros = 5_300_000, brakeAt = brakeAt, minKmh = minKmh)

    @Test
    fun `at a corner without a start the cue says the change - never a distance to the apex`() {
        val later = advise(pass(brakeAt = 80.0), target, bare)
        assertEquals(Advice.BrakeLater(20), later)
        assertEquals("Szóstka, hamuj 20 metrów później", PolishPhrases.corner(bare, later!!))
        val earlier = advise(pass(brakeAt = 125.0, minKmh = 55.0), target, bare)
        assertEquals("Szóstka, hamuj 25 metrów wcześniej", PolishPhrases.corner(bare, earlier!!))
        assertEquals("Turn 6, brake 25 metres earlier", Phrases.corner(bare, earlier))
        assertFalse(PolishPhrases.corner(bare, earlier).contains("340"))
    }

    @Test
    fun `with a corner start the brake point is said as metres before it`() {
        val started = bare.copy(entryAt = 280.0)
        val later = advise(pass(brakeAt = 80.0), target, started)
        assertEquals(Advice.BrakeLater(20, at = 180), later)
        assertEquals("Szóstka, hamuj 20 metrów później, 180 przed zakrętem", PolishPhrases.corner(started, later!!))
    }

    @Test
    fun `each number has its unit - in both languages`() {
        val pl = PolishPhrases
        assertEquals("Szóstka, szybciej w apeksie o 10 kilometrów na godzinę", pl.corner(bare, Advice.CarrySpeed(10)))
        assertEquals("Szóstka, gaz 15 metrów przed apeksem", pl.corner(bare, Advice.Throttle(5, afterApex = -15)))
        assertEquals(
            "Szóstka, prostuj 10 metrów wcześniej",
            pl.corner(bare, Advice.Steer(SteerAdvice.OpenEarlier(10))),
        )
        assertEquals("Turn 6, 10 kilometres an hour faster at the apex", Phrases.corner(bare, Advice.CarrySpeed(10)))
        assertEquals(
            "Turn 6, throttle 15 metres before the apex",
            Phrases.corner(bare, Advice.Throttle(5, afterApex = -15)),
        )
        assertEquals(
            "Turn 6, straighten 1 metre earlier",
            Phrases.corner(bare, Advice.Steer(SteerAdvice.OpenEarlier(1))),
        )
        assertEquals("kilometr", pl.kilometres(1))
        assertEquals(listOf("kilometry", "kilometrów", "kilometry"), listOf(4, 12, 22).map(pl::kilometres))
    }

    @Test
    fun `every cue with its unit is joined from pre-rendered clips`() {
        for (book in listOf(Phrases, PolishPhrases)) {
            val cues = (1..60).flatMap { n ->
                listOf(
                    book.corner(bare, Advice.BrakeLater(n)),
                    book.corner(bare, Advice.BrakeEarlier(n)),
                    book.corner(bare, Advice.BrakeLater(n, at = n * 5)),
                    book.corner(bare, Advice.BrakeEarlier(n, at = n * 5)),
                    book.corner(bare, Advice.CarrySpeed(n)),
                    book.corner(bare, Advice.Throttle(5, afterApex = n)),
                    book.corner(bare, Advice.Throttle(5, afterApex = -n)),
                    book.corner(bare, Advice.Steer(SteerAdvice.OpenEarlier(n)), Advice.Throttle(5, afterApex = n)),
                )
            }
            for (cue in cues) assertTrue(CueClips.covers(cue, book), cue)
        }
    }

    @Test
    fun `a short straight drops the brake point - not the unit`() {
        val a = Advice.BrakeEarlier(25, at = 180)
        val cue = Cue(1, 0, 4, CueKind.Corner, PolishPhrases.corner(bare, a), 6, a, turn = 6)
        assertEquals("Szóstka, hamuj 25 metrów wcześniej", PolishPhrases.shortCorner(cue))
        assertTrue(
            PolishPhrases.durationMicros(PolishPhrases.shortCorner(cue)!!) < PolishPhrases.durationMicros(cue.text),
        )
        val plain = Advice.BrakeEarlier(25)
        assertNull(PolishPhrases.shortCorner(cue.copy(text = PolishPhrases.corner(bare, plain), advice = plain)))
    }
}
