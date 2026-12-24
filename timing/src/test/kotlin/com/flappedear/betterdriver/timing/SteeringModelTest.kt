@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.timing

import com.flappedear.betterdriver.recorder.ImportOrigin
import com.flappedear.betterdriver.recorder.Provenance
import com.flappedear.betterdriver.recorder.SessionInfo
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.SteerSample
import com.flappedear.betterdriver.timing.steering.SteeringModel
import com.flappedear.betterdriver.timing.steering.SteeringSource
import com.flappedear.betterdriver.timing.steering.improvedSteering
import com.flappedear.betterdriver.timing.steering.pushDifference
import com.flappedear.betterdriver.timing.steering.steeringAdvice
import com.flappedear.betterdriver.timing.steering.steeringModelFor
import com.flappedear.betterdriver.timing.steering.steeringPass
import com.flappedear.betterdriver.timing.steering.wheelForBend
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FBBD-570. The second geometry is synthetic and says nothing about an F4. */
class SteeringModelTest {
    private val synthetic = SteeringModel("fixture", 18.0, 3.0, SteeringSource.VerifiedProfile)

    private fun samples(car: SteeringModel, bend: Double, excess: Double = 0.0): List<SteerSample> {
        val wheel = wheelForBend(bend, car.ratio, car.wheelbaseMeters) + excess
        return List(5) { SteerSample(it * 5.0, wheel, bend) }
    }

    @Test
    fun `two radii produce zero push for both cars and a real excess still gives Less`() {
        for (car in listOf(SteeringModel.Frs, synthetic)) {
            val slow = assertNotNull(steeringPass(samples(car, 0.025), true, car))
            val target = assertNotNull(steeringPass(samples(car, 0.010), true, car))
            assertEquals(0.0, assertNotNull(slow.pushDeg), 1e-9)
            assertEquals(0.0, assertNotNull(target.pushDeg), 1e-9)
            assertTrue(steeringAdvice(slow, target, null).isEmpty())

            val pushed = assertNotNull(steeringPass(samples(car, 0.025, 20.0), true, car))
            assertEquals(20.0, assertNotNull(pushed.pushDeg), 1e-9)
            assertEquals(listOf<SteerAdvice>(SteerAdvice.Less), steeringAdvice(pushed, target, null))
            assertTrue(improvedSteering(SteerAdvice.Less, pushed, slow))
        }
    }

    @Test
    fun `a simulator wheel alone cannot reproduce the old false 17 degree difference`() {
        val a = samples(synthetic, 0.025)
        val b = samples(synthetic, 0.010)
        val slow = assertNotNull(steeringPass(a, true))
        val target = assertNotNull(steeringPass(b, true))
        assertEquals(29.49, slow.peakDeg - wheelForBend(0.025), 0.01)
        assertEquals(11.80, target.peakDeg - wheelForBend(0.010), 0.01)
        assertNull(slow.pushDeg)
        assertNull(target.pushDeg)
        assertTrue(steeringAdvice(slow, target, null).isEmpty())
        assertEquals(slow, assertNotNull(steeringPass(a, true, synthetic)).copy(model = null, pushDeg = null))
    }

    @Test
    fun `missing invalid or unverified geometry cannot establish a comparison`() {
        val trace = samples(synthetic, 0.025, 25.0)
        val known = assertNotNull(steeringPass(trace, true, synthetic))
        for (invalid in listOf(
            synthetic.copy(ratio = Double.NaN), synthetic.copy(wheelbaseMeters = 0.0),
            synthetic.copy(ratio = -1.0), synthetic.copy(wheelbaseMeters = Double.POSITIVE_INFINITY),
            synthetic.copy(source = SteeringSource.Unverified),
            synthetic.copy(source = SteeringSource.FrsSpecification),
            synthetic.copy(profile = ""),
        )) {
            assertNull(invalid.token())
            val pass = assertNotNull(steeringPass(trace, true, invalid))
            assertNull(pass.pushDeg)
            assertEquals(known.peakDeg, pass.peakDeg)
        }
        for (model in listOf(null, synthetic.copy(profile = "another"), SteeringModel.Frs)) {
            val other = known.copy(model = model, pushDeg = 0.0)
            assertNull(known.pushDifference(other))
            assertTrue(steeringAdvice(known, other, null).isEmpty())
        }
    }

    @Test
    fun `each new recording selects its own geometry without borrowing the previous one`() {
        val first = SessionInfo(0L, car = "2013 Scion FR-S")
        assertEquals(SteeringModel.Frs, steeringModelFor(first))
        for (name in listOf("", "F4", "BRZ", "GR86", "F4 using FR-S adapter")) {
            assertNull(steeringModelFor(first.copy(car = name)))
        }
        assertNull(steeringModelFor(first.copy(imported = ImportOrigin("VBO", "session.vbo"))))
        for (demo in listOf(Provenance.DemoDevice, "Demo track", "Simulated GPS")) {
            assertNull(steeringModelFor(first.copy(devices = listOf(demo))))
        }
        assertEquals(SteeringModel.Frs, steeringModelFor(first.copy(car = "FR-S")))
        assertEquals(synthetic, SteeringModel.fromToken(synthetic.token()))
        assertNull(SteeringModel.fromToken("VerifiedProfile:fixture:18.0"))
        assertNull(SteeringModel.fromToken("FrsSpecification:scion_frs_2013:18.0:3.0"))
        assertNull(SteeringModel.fromToken(null))
    }
}
