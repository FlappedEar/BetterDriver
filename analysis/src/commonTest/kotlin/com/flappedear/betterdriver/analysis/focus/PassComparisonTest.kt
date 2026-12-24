package com.flappedear.betterdriver.analysis.focus

import com.flappedear.betterdriver.analysis.corners.CornerPass
import com.flappedear.betterdriver.analysis.takeaways.TakeawayLesson
import com.flappedear.betterdriver.analysis.takeaways.cornerTakeaway
import com.flappedear.betterdriver.recorder.Confidence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// FBBD-540: what the faster passes through a corner did differently, named even when the time to
// gain is a tenth or two, and why nothing is named when nothing differs.
class PassComparisonTest {
    @Suppress("LongParameterList") // Every value of a pass, each with its usual one.
    private fun pass(
        seconds: Double,
        minKmh: Double = 126.0,
        entryKmh: Double = 180.0,
        exitKmh: Double = 150.0,
        braking: Double? = 400.0,
        brakingProvenance: String = "measured",
        release: Double? = 440.0,
        pickup: Double? = 480.0,
        coasting: Double? = 0.3,
        pressure: Double? = null,
        confidence: Confidence = Confidence.HIGH,
    ) = PassValues(
        seconds = seconds,
        brakingPointMeters = braking,
        brakingProvenance = brakingProvenance,
        brakeReleaseMeters = release,
        brakePressure = pressure,
        brakePressureUnit = if (pressure != null) "%" else "",
        entrySpeed = entryKmh,
        minimumSpeed = minKmh,
        exitSpeed = exitKmh,
        speedUnit = "km/h",
        pickupMeters = pickup,
        pickupProvenance = "measured",
        coastingSeconds = coasting,
        coastingProvenance = "measured",
        confidence = confidence,
    )

    @Test
    fun aFewKmhAtTheApexAreNamedForATenthOfASecond() {
        // Medians 129.5 against 126 (2.8 %): below the fixed 3 % of before, above the scaled threshold.
        val faster = listOf(pass(7.00, minKmh = 129.0), pass(7.02, minKmh = 130.0))
        val other = listOf(7.12, 7.13, 7.14, 7.12, 7.15).map { pass(it, minKmh = 126.0) }
        val c = comparePasses(faster, other, gainOf(faster, other))
        assertEquals(listOf(FocusMetric.MinimumSpeed), c.changes.map { it.metric })
        assertEquals(3.5, c.changes.single().delta, 1e-9)
        assertNull(c.noChange)
        // Without the time to gain it is the fixed threshold of before: nothing.
        assertTrue(comparePasses(faster, other, null).changes.isEmpty())
        assertEquals(
            "Your 2 fastest passes carried 4 km/h more minimum speed than your other 5.",
            changeText(c.changes, 2, 5, Confidence.HIGH),
        )
    }

    @Test
    fun throttleBrakeReleaseAndCoastingAreCompared() {
        val faster = listOf(
            pass(6.90, release = 446.0, pickup = 472.0, coasting = 0.1),
            pass(6.92, release = 447.0, pickup = 473.0, coasting = 0.1),
        )
        val other = (0..3).map { pass(7.10 + it * 0.01, release = 440.0, pickup = 480.0, coasting = 0.4) }
        val c = comparePasses(faster, other, gainOf(faster, other))
        assertEquals(
            listOf(FocusMetric.BrakeRelease, FocusMetric.Coasting, FocusMetric.ThrottlePickup),
            c.changes.map { it.metric },
        )
        assertEquals(
            "Your 2 fastest passes came off the brake 7 m later, rolled 0.3 s shorter off both pedals and " +
                "went back on the throttle 8 m earlier than your other 4.",
            changeText(c.changes, 2, 4, Confidence.HIGH),
        )
    }

    @Test
    fun brakePressureOnlyWithABrakeChannel() {
        val faster = listOf(pass(6.9, pressure = 92.0), pass(6.92, pressure = 95.0))
        val other = (0..3).map { pass(7.1, pressure = 80.0) }
        val c = comparePasses(faster, other, gainOf(faster, other))
        assertEquals(listOf(FocusMetric.BrakePressure), c.changes.map { it.metric })
        assertTrue(c.changes.single().delta > 0)
        assertFalse(FocusMetric.PeakDeceleration in c.compared)
    }

    @Test
    fun aSingleMatchingSpeedDoesNotEstablishCause() {
        fun pass(seconds: Double) = PassValues(seconds, minimumSpeed = 100.0, speedUnit = "km/h")
        val info = comparePasses(List(2) { pass(7.0) }, List(3) { pass(7.4) }, 0.4)
        val text = noChangeText(info.noChange, info.compared, Confidence.HIGH)
        assertEquals("No clear change in minimum speed. The cause of the time difference is unclear.", text)
        check("the difference is in the line" !in text) { "${info.compared} / $text" }
    }

    @Test
    fun onlyDistinctRepeatedPathsBeyondBothGpsErrorsSupportALineHypothesis() {
        val fast = PassValues(
            7.0, minimumSpeed = 100.0, speedUnit = "km/h", lineOffsetMeters = -1.0, gpsAccuracyMeters = 1.0,
        )
        val other = fast.copy(seconds = 7.4, lineOffsetMeters = 1.5)
        fun text(second: PassValues): String {
            val c = comparePasses(listOf(fast, fast), listOf(other, second), 0.4)
            return noChangeText(c.noChange, c.compared, Confidence.HIGH, c.separatedLines)
        }
        assertTrue("line may have contributed" in text(other))
        assertFalse("line" in text(other.copy(lineOffsetMeters = 1.0)))
        assertFalse("line" in text(other.copy(gpsAccuracyMeters = null)))
        assertFalse("line" in text(other.copy(gpsAccuracyMeters = 0.0)))
        assertFalse("line" in text(other.copy(lineOffsetMeters = Double.NaN)))
        assertFalse("line" in text(other.copy(confidence = Confidence.LOW)))
        assertFalse("line" in text(other.copy(lineOffsetMeters = -3.0)))
    }

    @Test
    fun gpsOnlyBrakingPointsNeedFiveMetresAndCarryNoNumber() {
        // A real track with GPS alone: braking inferred from the deceleration, no pedals.
        fun gps(seconds: Double, braking: Double) = PassValues(
            seconds = seconds, brakingPointMeters = braking, brakingProvenance = "inferred",
            minimumSpeed = 90.0, entrySpeed = 140.0, exitSpeed = 120.0, speedUnit = "km/h",
        )
        val other = (0..3).map { gps(6.2, 300.0) }
        val four = comparePasses(listOf(gps(6.0, 304.0), gps(6.0, 304.0)), other, 0.2)
        assertTrue(four.changes.isEmpty())
        assertEquals(NoChangeReason.SameDriving, four.noChange)
        assertEquals(
            listOf(FocusMetric.BrakingPoint, FocusMetric.EntrySpeed, FocusMetric.MinimumSpeed, FocusMetric.ExitSpeed),
            four.compared,
        )
        val eight = comparePasses(listOf(gps(6.0, 308.0), gps(6.0, 308.0)), other, 0.2)
        val braking = eight.changes.single()
        assertEquals(FocusMetric.BrakingPoint, braking.metric)
        assertFalse(braking.precise)
        assertEquals(
            "Your 2 fastest passes braked later than your other 4.",
            changeText(eight.changes, 2, 4, Confidence.HIGH),
        )
    }

    @Test
    fun nothingDifferentNamesOnlyTheComparedMetricsAndTooFewSaysSo() {
        val alike = (0..5).map { pass(7.0 + it * 0.03) }
        val c = comparePasses(alike.take(2), alike.drop(2), gainOf(alike.take(2), alike.drop(2)))
        assertEquals(NoChangeReason.SameDriving, c.noChange)
        val explanation = noChangeText(c.noChange, c.compared, Confidence.HIGH)
        assertTrue("braking point" in explanation && "minimum speed" in explanation)
        assertTrue("throttle pickup" in explanation && "unclear" in explanation)
        assertFalse("line" in explanation)
        val few = comparePasses(alike.take(2), alike.drop(5), 0.1)
        assertEquals(NoChangeReason.TooFewPasses, few.noChange)
        assertEquals(
            "Too few passes to compare yet: drive it a few more laps.",
            noChangeText(few.noChange, few.compared, Confidence.MEDIUM),
        )
        assertEquals("", noChangeText(few.noChange, few.compared, Confidence.LOW))
    }

    @Test
    fun aLowConfidencePassTakesTheNumberAway() {
        val faster = listOf(pass(7.0, minKmh = 132.0, confidence = Confidence.MEDIUM), pass(7.0, minKmh = 132.0))
        val other = (0..3).map { pass(7.15, minKmh = 126.0) }
        val change = comparePasses(faster, other, 0.15).changes.single()
        assertEquals(Confidence.MEDIUM, change.confidence)
        assertFalse(change.precise)
    }

    @Test
    fun atMostThreeChangesTheLargestKept() {
        val faster = listOf(
            pass(6.5, minKmh = 135.0, entryKmh = 190.0, exitKmh = 165.0, braking = 410.0, pickup = 470.0),
            pass(6.5, minKmh = 135.0, entryKmh = 190.0, exitKmh = 165.0, braking = 410.0, pickup = 470.0),
        )
        val other = (0..3).map { pass(7.1, minKmh = 126.0, entryKmh = 186.0, exitKmh = 156.0, braking = 400.0) }
        val c = comparePasses(faster, other, 0.6)
        assertEquals(MaxCornerChanges, c.changes.size)
        // In driving order.
        assertEquals(c.changes.map { it.metric }, c.changes.map { it.metric }.sortedBy { DrivingOrder.indexOf(it) })
        // The exit speed (9 km/h over a 4.7 km/h threshold) is the smallest against its threshold.
        assertEquals(
            listOf(FocusMetric.BrakingPoint, FocusMetric.MinimumSpeed, FocusMetric.ThrottlePickup),
            c.changes.map { it.metric },
        )
    }

    @Test
    fun theBestPassAgainstTheUsualNamesTheApexSpeed() {
        // Arek, 2026-12-04, iRacing Silverstone National, Corner 3: 132 km/h at the apex on the fastest
        // lap against a usual 126, a tenth of a second. Before: "drive it like lap 1".
        fun cp(lap: Int, seconds: Double, minKmh: Double) = CornerPass(
            lapIndex = lap - 1, lapNumber = lap, entryTime = lap * 90.0, exitTime = lap * 90.0 + seconds,
            seconds = seconds, brakingTime = null, brakingBeforeEntryMeters = 40.0, brakingInferred = false,
            minimumSpeed = minKmh, speedUnit = "km/h",
        )
        val c = cornerTakeaway(
            "t3", "Turn 3",
            listOf(cp(1, 6.40, 132.0), cp(2, 6.52, 126.0), cp(3, 6.51, 125.0), cp(4, 6.50, 127.0), cp(5, 6.53, 126.0)),
        )!!
        assertEquals(TakeawayLesson.CarrySpeed, c.lesson)
        val speed = c.changes.single { it.metric == FocusMetric.MinimumSpeed }
        assertEquals(6.0, speed.delta, 1e-9)
        assertNull(c.noChange)
    }

    @Test
    fun aRepeatedBestWithNoDifferenceSaysWhy() {
        fun cp(lap: Int, seconds: Double) = CornerPass(
            lapIndex = lap - 1, lapNumber = lap, entryTime = lap * 90.0, exitTime = lap * 90.0 + seconds,
            seconds = seconds, brakingTime = null, brakingBeforeEntryMeters = 40.0, brakingInferred = false,
            minimumSpeed = 126.0, speedUnit = "km/h",
        )
        val c = cornerTakeaway("t2", "Turn 2", listOf(cp(1, 7.23), cp(2, 7.08), cp(3, 7.24), cp(4, 7.22)))!!
        assertEquals(TakeawayLesson.RepeatBest, c.lesson)
        assertEquals(NoChangeReason.SameDriving, c.noChange)
        assertTrue(c.changes.isEmpty())
    }
}
