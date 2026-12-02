@file:Suppress("MagicNumber") // A made-up right-left and what the search must find there.

package com.flappedear.betterdriver.analysis.sim

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Acceptance test 3 of the model line (FBBD-513): a mistake shared by every lap is found without a
 * lap to copy, and a gain into a complex that is lost out of it is turned down. Made-up track and
 * laps; nothing here is a real drive.
 */
class ComplexStudyTest {
    private val rl = RightLeft

    private fun study(offsets: DoubleArray, count: Int = 6) =
        studyComplex(rl.corridor, rl.span, rl.passes(offsets, rl.trueCar, RightLeft.DriverShare, count), rl.shownCar)

    private val mistaken by lazy { assertNotNull(study(rl.mistaken)) }

    @Test
    fun aMistakeOnEveryLapIsFoundWithNoLapToCopy() {
        val change = assertNotNull(mistaken.advised, "the shared mistake is worth a change")
        // Every lap runs wide to the left out of the right-hander; the change is to stay right there.
        assertTrue(change.bump.meters <= -1.0, "to the right: ${change.bump}")
        assertTrue(abs(change.bump.station - rl.link) <= 10, "between the corners: ${change.bump}, link ${rl.link}")
        assertTrue(change.robust && change.gainSeconds > 0.2, "gain ${change.gainSeconds}")
        assertTrue(assertNotNull(mistaken.cautiousChangeSeconds) >= 0.05)
        // No lap of his is better there: the line he drives is the mistake itself.
        assertTrue(mistaken.baseOffsets[rl.link] > 2.0, "his line is wide left at the link")
        // Geometry, not pace: the fastest changed line beats his own at the car's limits by more than the one change.
        assertTrue(mistaken.geometryGainSeconds >= change.gainSeconds)
        assertTrue(mistaken.line.offsets[rl.link] < mistaken.baseOffsets[rl.link] - 1.0)
    }

    @Test
    fun theChangeHoldsOnARunTheSearchNeverSaw() {
        val change = assertNotNull(mistaken.advised)
        // The driver's true line, the true car at his pace, every station, from the stretch's start to its end.
        val changed = DoubleArray(rl.corridor.size) { rl.mistaken[it] + change.bump.at(it) }
        val gained = rl.driven(rl.mistaken) - rl.driven(changed)
        assertTrue(gained > 0.1, "gained $gained s on the independent run")
        // And by half, and at a pace nearer the limit: it does not need hitting exactly.
        val half = DoubleArray(rl.corridor.size) { rl.mistaken[it] + change.bump.at(it) / 2 }
        assertTrue(rl.driven(rl.mistaken) - rl.driven(half) > 0.0)
        assertTrue(rl.driven(rl.mistaken, share = 1.0) - rl.driven(changed, share = 1.0) > 0.0)
        // The model's word for it is of the same size as what the run shows.
        val said = assertNotNull(mistaken.changeAtDriverPaceSeconds)
        assertTrue(gained in said / 2..said * 2, "the model said $said s, the run shows $gained s")
    }

    @Test
    fun aSoundLineIsLeftAlone() {
        val sound = assertNotNull(study(rl.sound))
        assertNull(sound.advised, "change ${sound.change?.bump} cautious ${sound.cautiousChangeSeconds}")
        assertTrue(sound.geometryGainSeconds < mistaken.geometryGainSeconds / 2)
    }

    @Test
    fun aGainIntoTheComplexLostOutOfItIsTurnedDown() {
        // On the sound line, running 2 m wide out of the right: quicker to the left-hander, slower after it.
        val search = LineSearch(rl.corridor, rl.span, rl.shownCar, 34.0, rl.room, rl.sound)
        val wide = LineBump(rl.link, 20, 2.0)
        val tried = search.drive(DoubleArray(rl.corridor.size) { rl.sound[it] + wide.at(it) })
        assertTrue(tried.drivable)
        val own = search.baseDrive.profile.timesSeconds
        fun ahead(station: Int) = (station - rl.span.from).let { own[it] - tried.profile.timesSeconds[it] }
        assertTrue(ahead(rl.link) > 0.05, "ahead at the link by ${ahead(rl.link)} s")
        assertTrue(ahead(rl.leftStart) > 0.05, "still ahead into the left by ${ahead(rl.leftStart)} s")
        assertTrue(ahead(rl.span.horizon) < -0.2, "behind at the horizon by ${-ahead(rl.span.horizon)} s")
        // Judged at the horizon, it is a loss, and the search does not offer it.
        assertTrue(assertNotNull(search.gainOf(wide, whole = true)) < 0.0)
        val offered = search.bestSingle()
        val elsewhere = offered == null || offered.bump.meters < 0.0 || abs(offered.bump.station - rl.link) > 20
        assertTrue(elsewhere, "offered ${offered?.bump}")
    }

    @Test
    fun theSameLapsGiveTheSameAnswer() {
        val again = assertNotNull(study(rl.mistaken))
        assertEquals(mistaken.change?.bump, again.change?.bump)
        assertEquals(mistaken.cautiousChangeSeconds, again.cautiousChangeSeconds)
    }

    @Test
    fun twoPassesSayTooLittle() {
        assertNull(study(rl.mistaken, count = 2))
    }

    @Test
    fun theModelsErrorIsMeasuredOnPassesItHasNotSeen() {
        val error = assertNotNull(mistaken.error)
        assertEquals(6, error.passes)
        // Laps a hundredth apart in pace over a 21 s stretch: about 0.2 s between them.
        assertTrue(error.spreadSeconds in 0.05..0.4, "spread ${error.spreadSeconds}")
        assertTrue(abs(error.biasSeconds) < 0.05, "bias ${error.biasSeconds}")
        assertTrue(mistaken.driverShare in 0.85..1.0, "share ${mistaken.driverShare}")
        assertTrue(mistaken.paceGainSeconds > 0.0)
    }
}
