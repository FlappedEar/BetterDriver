@file:Suppress("MagicNumber") // A made-up car's limits and what the estimate makes of them.

package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import com.flappedear.betterdriver.analysis.weather.Surface
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime

/** A model's envelope as a table, one band a line: each limit, its basis (D, A or ?), manoeuvres and spread. */
fun CapabilityModel.table(): String {
    fun cell(l: GgvLimit): String {
        val g = l.g.toString().padEnd(5, '0').take(5)
        val text = "$g${l.basis.name.first()} ${"${l.manoeuvres}".padStart(3)} ±${l.spreadG}"
        return (if (l.basis == LimitBasis.Unknown) "      ?" else text).padEnd(19)
    }
    val head = "${conditions.key} v$modelVersion, ${sources.size} sessions, $samples samples\n" +
        "blend ${envelope.blend} (shown $blendDemonstrated, ${blendPool.count} manoeuvres), grade corrected " +
        "$gradeCorrected, brake confirmed $brakeConfirmed, drive confirmed $driveConfirmed\n" +
        "manoeuvres $manoeuvres\nevidence $evidence\n" +
        " km/h  brake              drive              left               right\n"
    return head + envelope.bands.joinToString("\n") { b ->
        b.speedKmh.toInt().toString().padStart(5) + "  " + Axis.entries.joinToString("") { cell(b.limit(it)) }
    }
}

class CapabilityEstimateTest {
    private val car = TrueCar()
    private val dry = Conditions(Surface.Dry, "semi slick", source = "driver", atUtcMillis = Start)

    private fun model(drive: SyntheticDrive, pedals: Boolean = true, altitude: Boolean = false, id: String = "s1") =
        estimateCapability(drive.samples(pedals, altitude), dry, id, Start, laps = 8)

    private fun truth(car: TrueCar, axis: Axis, kmh: Double) = when (axis) {
        Axis.Brake -> car.brakeG
        Axis.Drive -> car.driveG(kmh)
        Axis.Left -> car.leftG
        Axis.Right -> car.rightG
    }

    /** Every demonstrated limit is the car's within its own spread and within 0.05 g; returns how many there are. */
    private fun assertRecovers(model: CapabilityModel, car: TrueCar): Int {
        var demonstrated = 0
        for (band in model.envelope.bands) {
            for (axis in Axis.entries) {
                val limit = band.limit(axis)
                if (limit.basis != LimitBasis.Demonstrated) continue
                demonstrated++
                val off = abs(limit.g - truth(car, axis, band.speedKmh))
                assertTrue(off <= minOf(limit.spreadG, 0.05), "$axis at ${band.speedKmh}: $limit is $off off")
                assertTrue(limit.manoeuvres >= 2)
            }
        }
        return demonstrated
    }

    @Test
    fun aKnownEnvelopeIsRecoveredFromADriverAtTheLimit() {
        for (hz in listOf(10.0, 20.0, 25.0)) {
            val drive = syntheticDrive(car, DriveOptions(hz = hz))
            val model = model(drive)
            println("At $hz Hz:\n${model.table()}")
            // Braking in six bands, the pulls in seven, and the four corners, each in its own band.
            assertTrue(assertRecovers(model, car) >= 17, model.table())
            // Eight laps of four corners: every braking, pull and corner is one manoeuvre.
            assertEquals(AxisCounts(brake = 32, drive = 32, left = 16, right = 16), model.manoeuvres)
            for (kmh in listOf(50.0, 90.0)) {
                assertEquals(LimitBasis.Demonstrated, model.envelope.limit(kmh / 3.6, Axis.Left).basis)
                assertEquals(8, model.envelope.limit(kmh / 3.6, Axis.Left).manoeuvres)
            }
            for (kmh in listOf(70.0, 110.0)) assertEquals(8, model.envelope.limit(kmh / 3.6, Axis.Right).manoeuvres)
            // Every lap brakes through 100 to 120 km/h for three of its corners at least.
            assertTrue(model.envelope.limit(110 / 3.6, Axis.Brake).manoeuvres >= 24)
            assertEquals(car.brakeG, demonstrated(model.envelope, 110 / 3.6, Axis.Brake)!!, 0.03)
            assertEquals(car.brakeG, model.envelope.highest(Axis.Brake)!!.g, 0.03)
            assertTrue(model.envelope.highest(Axis.Drive)!!.g > 0.3)
            // The trail braking is not a limit of either axis: where the car only trails, the limit is a neighbour's.
            assertEquals(LimitBasis.Assumed, model.envelope.limit(50 / 3.6, Axis.Brake).basis)
            assertEquals(LimitBasis.Assumed, model.envelope.limit(70 / 3.6, Axis.Left).basis)
            assertTrue(model.envelope.known)
            assertTrue(model.blendDemonstrated)
            assertEquals(car.blend, model.envelope.blend!!, 0.3)
            assertTrue(model.brakeConfirmed && model.driveConfirmed)
            assertFalse(model.gradeCorrected)
            assertTrue(Axis.entries.all { model.atLimit(it) }, model.evidence.toString())
            assertEquals(1, model.sources.size)
        }
    }

    @Test
    fun aDriverWhoNeverBrakesAndTurnsAtOnceGetsNoBlend() {
        // A blend of a half in the generator: the brake is all but off before the car turns in.
        val square = syntheticDrive(TrueCar(blend = 0.5), DriveOptions())
        val model = model(square)
        println(model.table())
        assertEquals(UndemonstratedBlend, model.envelope.blend)
        assertFalse(model.blendDemonstrated)
    }

    @Test
    fun aKerbStrikeMovesNoLimit() {
        val clean = model(syntheticDrive(car))
        // On a straight: 0.1 s of 1.8 g to the left, two samples at 20 Hz.
        val straight = syntheticDrive(car)
        val at = straight.indexAt(straight.pulls[5] + 2.0)
        for (i in at until at + 2) straight.across[i] = 1.8
        assertEquals(clean.envelope, model(straight).envelope)
        // In every left corner, where the car is at its limit already: still nowhere near 1.8 g.
        val corners = syntheticDrive(car)
        corners.holds.filterIndexed { k, _ -> k % 2 == 0 }.forEach { (from, _) ->
            val i = corners.indexAt(from + 1.0)
            corners.across[i] = 1.8
            corners.across[i + 1] = 1.8
        }
        val struck = model(corners)
        for ((a, b) in clean.envelope.bands.zip(struck.envelope.bands)) {
            assertEquals(a.left.g, b.left.g, 0.02)
            assertEquals(a.copy(left = b.left), b)
        }
    }

    @Test
    fun whatIsNearALossOfSignalIsIgnored() {
        val whole = syntheticDrive(car)
        val clean = model(whole)
        // Two seconds lost in the middle of a pull, with the nonsense a receiver gives either side of it:
        // 1.6 g of "braking", the pedal seemingly applied.
        val at = whole.pulls[9] + 3.0
        for (i in whole.indexAt(at - 0.9) until whole.indexAt(at + 2.9)) {
            whole.along[i] = -1.6
            whole.brake[i] = 1.0
        }
        val lost = model(whole.without(at, at + 2.0))
        assertEquals(clean.envelope.bands.map { it.brake }, lost.envelope.bands.map { it.brake })
        assertEquals(clean.manoeuvres.brake, lost.manoeuvres.brake)
        // Without the loss the same nonsense is a manoeuvre like any other: it is the gap that rules it out.
        assertEquals(clean.manoeuvres.brake + 1, model(whole).manoeuvres.brake)
        // A corner whose middle is lost is no manoeuvre: 0.25 s is left of it either side.
        val (from, to) = whole.holds[4]
        val corner = model(syntheticDrive(car).without(from + 0.25, to - 0.25))
        assertEquals(clean.manoeuvres.left - 1, corner.manoeuvres.left)
    }

    @Test
    fun oneManoeuvreIsAssumedAndNoneIsUnknown() {
        // One lap of one corner: one braking, one pull, one left turn.
        val once = estimateCapability(
            syntheticDrive(car, DriveOptions(laps = 1, turns = listOf(Turn(70.0, true, 130.0)))).samples(),
            dry, "s1", Start,
        )
        println(once.table())
        assertEquals(AxisCounts(brake = 1, drive = 1, left = 1, right = 0), once.manoeuvres)
        val limits = once.envelope.bands.flatMap { b -> Axis.entries.map { it to b.limit(it) } }
        assertTrue(limits.none { it.second.basis == LimitBasis.Demonstrated })
        for ((axis, limit) in limits) {
            if (axis == Axis.Right) {
                assertEquals(LimitBasis.Unknown, limit.basis)
            } else if (limit.basis == LimitBasis.Assumed) {
                assertTrue(limit.spreadG >= OnceSeenSpreadG && limit.manoeuvres <= 1)
            }
        }
        assertEquals(LimitBasis.Assumed, once.envelope.limit(70 / 3.6, Axis.Left).basis)
        assertEquals(car.leftG, once.envelope.limit(70 / 3.6, Axis.Left).g, 0.06)
        assertEquals(LimitBasis.Assumed, once.envelope.limit(100 / 3.6, Axis.Brake).basis)
        assertNull(demonstrated(once.envelope, 100 / 3.6, Axis.Brake))
        assertFalse(once.envelope.known)
        assertFalse(once.envelope.knownFor(Axis.Right))
        assertTrue(once.envelope.knownFor(Axis.Brake))
        assertFalse(once.blendDemonstrated)

        // A cruise: nothing to go by.
        val n = 600
        val cruise = CarSamples(
            DoubleArray(n) { it * 0.05 }, DoubleArray(n) { 25.0 }, DoubleArray(n), DoubleArray(n),
        )
        val nothing = estimateCapability(cruise, dry, "s0", Start)
        assertEquals(unknownEnvelope(), nothing.envelope)
        assertTrue(nothing.envelope.bands.all { b -> b.limits.all { it.basis == LimitBasis.Unknown } })
        assertEquals(AxisCounts(), nothing.manoeuvres)
        assertTrue(nothing.samples in n - 42..n - 38)
    }

    @Test
    fun aCalmLapGivesLowLimitsThatAreNotTheCars() {
        val calm = estimateCapability(
            syntheticDrive(car, DriveOptions(laps = 1, use = { 0.45 })).samples(), dry, "s1", Start, laps = 1,
        )
        println(calm.table())
        val values = calm.envelope.bands.flatMap { it.limits }.filter { it.basis != LimitBasis.Unknown }
        assertTrue(values.isNotEmpty() && values.all { it.g < 0.55 })
        assertTrue(calm.manoeuvres.brake == 4 && calm.manoeuvres.left == 2)
        // Half throttle is not full throttle: the drive is not known from it.
        assertEquals(0, calm.manoeuvres.drive)
        for (axis in Axis.entries) {
            assertEquals(LimitEvidence.TooFew, calm.evidence.of(axis))
            assertFalse(calm.atLimit(axis))
        }
    }

    @Test
    fun aDriverStillBuildingUpHasNotFoundTheLimit() {
        // Sixteen laps from half the car's grip to all of it: only the last laps come near the limit.
        val rising = estimateCapability(
            syntheticDrive(car, DriveOptions(laps = 16, use = { 0.5 + it / 30.0 })).samples(pedals = false),
            dry, "s1", Start, laps = 16,
        )
        println(rising.table())
        for (axis in listOf(Axis.Brake, Axis.Left, Axis.Right)) {
            assertEquals(LimitEvidence.Rising, rising.evidence.of(axis), "$axis")
            assertFalse(rising.atLimit(axis))
        }
    }

    @Test
    fun brakingWellUnderTheSideGripIsNotTheTyresLimit() {
        // The same 0.6 g of braking lap after lap, in a car that corners at 0.9 and 0.95 g.
        val gentle = TrueCar(brakeG = 0.6)
        val model = model(syntheticDrive(gentle))
        assertRecovers(model, gentle)
        assertEquals(LimitEvidence.UnderGrip, model.evidence.brake)
        assertFalse(model.atLimit(Axis.Brake))
        assertTrue(model.atLimit(Axis.Left) && model.atLimit(Axis.Right) && model.atLimit(Axis.Drive))
        // 0.85 g of braking is within what tyres of 0.95 g may do.
        assertTrue(model(syntheticDrive(TrueCar(brakeG = 0.85))).atLimit(Axis.Brake))
    }

    @Test
    fun withoutAPedalSlowingIsNotBraking() {
        // Every straight ends at 150 km/h with a lift of a second and a half at 0.3 g before the brake.
        val turns = DriveOptions.Lap.map { Turn(it.cornerKmh, it.left, 150.0) }
        val drive = syntheticDrive(car, DriveOptions(coastSeconds = 1.5, turns = turns))
        val seen = model(drive, pedals = false)
        val told = model(drive, pedals = true)
        println(seen.table())
        println(told.table())
        assertFalse(seen.brakeConfirmed)
        assertFalse(seen.driveConfirmed)
        assertTrue(told.brakeConfirmed)
        // From 150 to 134 km/h the car only coasts. Seen without a pedal that is a demonstrated "braking" of 0.3 g.
        val coasting = seen.envelope.limit(150 / 3.6, Axis.Brake)
        assertEquals(LimitBasis.Demonstrated, coasting.basis)
        assertEquals(0.3, coasting.g, 0.05)
        // With the pedal it is no braking at all: the band has none of its own and takes the next band's.
        val braking = told.envelope.limit(150 / 3.6, Axis.Brake)
        assertEquals(LimitBasis.Assumed, braking.basis)
        assertEquals(0, braking.manoeuvres)
        assertEquals(car.brakeG, braking.g, 0.05)
        assertRecovers(told, car)
    }

    @Test
    fun aHillIsNotTakenForBrakingWhenTheHeightIsKnown() {
        val turns = listOf(Turn(50.0, true, 130.0), Turn(70.0, false, 150.0))
        val flat = model(syntheticDrive(car, DriveOptions(turns = turns)))
        val hill = syntheticDrive(car, DriveOptions(turns = turns, sinGrade = 0.05))
        val corrected = model(hill, altitude = true)
        val uncorrected = model(hill, altitude = false)
        println(corrected.table())
        println(uncorrected.table())
        assertTrue(corrected.gradeCorrected)
        assertFalse(uncorrected.gradeCorrected)
        assertFalse(flat.gradeCorrected)
        assertRecovers(corrected, car)
        for (kmh in listOf(90.0, 110.0)) {
            val level = flat.envelope.limit(kmh / 3.6, Axis.Brake).g
            assertEquals(level, corrected.envelope.limit(kmh / 3.6, Axis.Brake).g, 0.02)
            // Uphill the speed falls 0.05 g faster than the tyres slow the car, and rises 0.05 g slower.
            assertEquals(level + 0.05, uncorrected.envelope.limit(kmh / 3.6, Axis.Brake).g, 0.02)
            val pull = flat.envelope.limit(kmh / 3.6, Axis.Drive).g
            assertEquals(pull, corrected.envelope.limit(kmh / 3.6, Axis.Drive).g, 0.02)
            assertEquals(pull - 0.05, uncorrected.envelope.limit(kmh / 3.6, Axis.Drive).g, 0.02)
        }
        // An accelerometer feels the road's push only: nothing to correct, and nothing is.
        val felt = hill.samples(altitude = true).let {
            CarSamples(
                it.timeSeconds, it.speedMps, DoubleArray(it.size) { i -> it.longitudinalG[i] + 0.05 }, it.lateralG,
                it.altitudeMeters, it.brake, it.throttle, LongitudinalSource.Accelerometer,
            )
        }
        val measured = estimateCapability(felt, dry, "s1", Start)
        assertTrue(measured.gradeCorrected)
        assertRecovers(measured, car)
    }

    @Test
    fun theGradeIsTheSlopeOfTheHeights() {
        val n = 400
        // 20 m/s for 20 s: flat for 200 m, then 5 % up; a second of signal lost at 300 m.
        val time = (0 until n).map { it * 0.05 }.filter { it < 15.0 || it > 16.0 }.toDoubleArray()
        val samples = CarSamples(
            time, DoubleArray(time.size) { 20.0 }, DoubleArray(time.size), DoubleArray(time.size),
            altitudeMeters = DoubleArray(time.size) { maxOf(0.0, time[it] * 20.0 - 200.0) * 0.05 },
        )
        val grade = roadGrade(samples, gapSecondsOf(samples.stepSeconds))!!
        assertEquals(0.0, grade[samples.timeSeconds.indexOfFirst { it >= 5.0 }], 1e-9)
        assertEquals(0.05, grade[samples.timeSeconds.indexOfFirst { it >= 13.0 }], 1e-4)
        assertEquals(0.05, grade[samples.timeSeconds.indexOfFirst { it >= 19.0 }], 1e-4)
        // Half way up the bend in the road the fitted line has half the slope.
        assertEquals(0.025, grade[samples.timeSeconds.indexOfFirst { it >= 10.0 }], 0.002)
        assertNull(roadGrade(CarSamples(time, samples.speedMps, samples.longitudinalG, samples.lateralG), 0.15))
        // One row with a height from nowhere (RaceChrono writes 0 m with its last): left out, the grade is unmoved.
        val faulty = samples.altitudeMeters!!.copyOf().also { it[100] = 190.0 }
        val unmoved = roadGrade(
            CarSamples(time, samples.speedMps, samples.longitudinalG, samples.lateralG, faulty), gapSecondsOf(0.05),
        )!!
        assertTrue(unmoved[100].isNaN())
        assertEquals(0.0, unmoved[90], 1e-9)
        assertEquals(0.0, unmoved[110], 1e-9)
    }

    @Test
    fun theBlendExponentPutsAPointOnTheEdge() {
        assertEquals(2.0, blendExponent(0.6, 0.8), 1e-6)
        assertEquals(1.0, blendExponent(0.5, 0.5), 1e-6)
        assertEquals(1.0, blendExponent(0.4, 0.4), 1e-6)
        assertEquals(MaxBlend, blendExponent(1.02, 0.5), 1e-6)
        assertEquals(MaxBlend, blendExponent(0.95, 0.95), 1e-6)
    }

    @Test
    fun aFifteenMinuteSessionIsEstimatedInNoTime() {
        // 15 minutes at 25 Hz: 22 500 samples, thirteen laps of the made-up track.
        val drive = syntheticDrive(car, DriveOptions(hz = 25.0, laps = 13, sinGrade = 0.01))
        val samples = drive.samples(altitude = true)
        assertTrue(samples.size in 21_500..23_500, "${samples.size} samples")
        estimateCapability(samples, dry, "warm", Start)
        val runs = 5
        val took = measureTime { repeat(runs) { estimateCapability(samples, dry, "s1", Start) } } / runs
        val seconds = samples.timeSeconds.last().toInt()
        println("Capability estimate of ${samples.size} samples ($seconds s at 25 Hz): $took")
        assertTrue(took.inWholeMilliseconds < 2000, "took $took")
    }

    private companion object {
        /** 12:00 UTC on 1 Dec 2026. */
        const val Start = 1_796_126_400_000L
    }
}
