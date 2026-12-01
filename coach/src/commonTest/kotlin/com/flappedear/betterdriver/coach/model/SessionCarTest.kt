@file:Suppress("MagicNumber") // Made-up laps.

package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.analysis.capability.Conditions
import com.flappedear.betterdriver.analysis.sim.DrivenSamples
import com.flappedear.betterdriver.analysis.weather.Surface
import com.flappedear.betterdriver.timing.geo.LocalFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The car model grown from a session's own drive (FBBD-512, FBBD-514). Made-up laps only. */
class SessionCarTest {
    private val frame = LocalFrame(ModelTrack.venue().origin)

    private fun laps(count: Int, pace: Double, from: Long = 0): DrivenSamples {
        val fixes = (0 until count).flatMap { lap ->
            ModelTrack.drive(ModelTrack.centre(), from + lap * ModelTrack.lapMicros(ModelTrack.centre(), pace), pace)
        }
        val xy = fixes.map { frame.toXy(it.lat, it.lon) }
        return DrivenSamples(
            DoubleArray(fixes.size) { fixes[it].tMicros / 1e6 }, DoubleArray(fixes.size) { xy[it].x },
            DoubleArray(fixes.size) { xy[it].y }, DoubleArray(fixes.size) { fixes[it].speedMps },
        )
    }

    private fun car(surface: () -> Surface = { Surface.Dry }) = SessionCar("s1", 0) { Conditions(surface()) }

    @Test
    fun aCalmLapShowsTheLayoutNotTheGrip() {
        val calm = assertNotNull(car().from(laps(1, pace = 0.4)))
        assertFalse(calm.known)
    }

    @Test
    fun lapsAtPaceShowWhatTheCarDoes() {
        val car = car()
        var model: CarModel? = null
        // Five laps, one at a time as the coach hands them over.
        repeat(5) { lap ->
            val from = lap * ModelTrack.lapMicros(ModelTrack.centre(), 0.9)
            model = car.from(laps(1, pace = 0.9, from = from))
        }
        val known = assertNotNull(model)
        assertTrue(known.known, "evidence ${car.capability?.evidence}")
        // He uses 0.9 of 1.05 g to the side and of 1.0 g on the brakes; no pedal says which slowing was braking.
        val at = known.limits.at(25.0)
        assertEquals(0.945, at.left / 9.80665, 0.08)
        assertEquals(0.945, at.right / 9.80665, 0.08)
        assertEquals(0.9, at.brake / 9.80665, 0.12)
        assertEquals(false, car.capability?.brakeConfirmed)
    }

    @Test
    fun rainStartsTheCarModelAgain() {
        var surface = Surface.Dry
        val car = car { surface }
        repeat(5) { lap -> car.from(laps(1, 0.9, lap * ModelTrack.lapMicros(ModelTrack.centre(), 0.9))) }
        val dry = assertNotNull(car.capability)
        surface = Surface.Wet
        val wet = assertNotNull(car.from(laps(1, 0.6, 6 * ModelTrack.lapMicros(ModelTrack.centre(), 0.9))))
        assertFalse(wet.known)
        assertEquals("wet", car.capability?.conditions?.surface?.text)
        assertTrue(dry.manoeuvres.left > (car.capability?.manoeuvres?.left ?: 0))
    }
}
