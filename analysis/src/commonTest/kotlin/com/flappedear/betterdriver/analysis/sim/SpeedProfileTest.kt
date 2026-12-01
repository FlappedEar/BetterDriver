@file:Suppress("MagicNumber") // Radii, limits and speeds of made-up roads, with their closed-form answers.

package com.flappedear.betterdriver.analysis.sim

import com.flappedear.betterdriver.analysis.data.StandardGravity
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeedProfileTest {
    private val g = StandardGravity

    /**
     * Acceptance test 2 of FBBD-509: a steady circle of 50 m radius, flat, 0.8 g of side grip, no
     * drag, flying start in the steady state. v = √(0.8 g · 50) = 19.806 m/s = 71.30 km/h and
     * T = 2π · 50 / v = 15.862 s.
     *
     * Tolerance, from the solver's resolution. The speed has none of its own: the three stations
     * the curvature is read from lie on the circle, so the radius is exact and only the corner-speed
     * iteration's 1e-4 m/s is left. The time is the path's length over that speed. Chords between
     * stations h apart are short by (h/R)²/24 of the length, which at h = 2 m is 6.7e-5, about 1 ms;
     * the path uses arcs instead, so the test allows that 1 ms as its bound and expects to be far inside.
     */
    @Test
    fun steadyCircleOfFiftyMetresAtPointEightG() {
        val spacing = 2.0
        val radius = 50.0
        val car = GgvEnvelope.flat(brakeG = 1.0, driveG = 0.3, lateralG = 0.8)
        val profile = speedProfile(circle(radius, spacing), car)
        val v = sqrt(0.8 * g * radius)
        val seconds = 2 * PI * radius / v
        assertEquals(71.30, v * 3.6, 0.005)
        assertEquals(15.862, seconds, 0.0005)
        val timeBound = seconds * (spacing / radius) * (spacing / radius) / 24
        assertTrue(timeBound < 0.0011)
        for (mps in profile.speedsMps) assertEquals(v, mps, 2e-4)
        assertEquals(seconds, profile.seconds, timeBound)
        assertTrue(profile.limits.all { it == SpeedLimit.Corner })
        assertTrue(profile.feasible)
        // Every station pulls 0.8 g to the left and nothing along the path.
        for (i in 0 until profile.path.size) {
            assertEquals(0.8, profile.acrossMps2(i) / g, 1e-4)
            assertEquals(0.0, profile.alongMps2(i), 1e-3)
        }
    }

    /** The same circle from stations 10 m apart: the arcs keep the time inside the chord bound for that spacing. */
    @Test
    fun aCoarseCircleStaysInsideItsBound() {
        val profile = speedProfile(circle(50.0, spacing = 10.0), GgvEnvelope.flat(1.0, 0.3, 0.8))
        val seconds = 2 * PI * 50.0 / sqrt(0.8 * g * 50.0)
        assertEquals(seconds, profile.seconds, seconds * (10.0 / 50.0) * (10.0 / 50.0) / 24)
        // And clockwise is the same lap: the right-hand limit is used, with the same value.
        val path = circle(50.0)
        val clockwise = SimPath(path.x.reversedArray(), path.y.reversedArray(), closed = true)
        assertTrue(clockwise.curvature.all { it < 0 })
        assertEquals(seconds, speedProfile(clockwise, GgvEnvelope.flat(1.0, 0.3, 0.8)).seconds, 0.0011)
    }

    /** From rest at a constant 0.5 g over 400 m: v = √(2as), t = √(2s/a), exact at any spacing. */
    @Test
    fun standingStartOnAStraight() {
        val a = 0.5 * g
        val profile = speedProfile(
            road(listOf(Piece(400.0)), spacing = 4.0), GgvEnvelope.flat(1.0, 0.5, 1.0), SpeedOptions(entryMps = 0.0),
        )
        assertEquals(sqrt(2 * a * 400.0), profile.speedsMps.last(), 1e-9)
        assertEquals(sqrt(2 * 400.0 / a), profile.seconds, 1e-9)
        assertEquals(SpeedLimit.Top, profile.limits.first())
        assertTrue(profile.limits.drop(1).all { it == SpeedLimit.Drive })
        // Uphill at 5 %, gravity takes g·sin(grade) off the drive.
        val grade = 0.05
        val uphill = speedProfile(
            road(listOf(Piece(400.0)), spacing = 4.0), GgvEnvelope.flat(1.0, 0.5, 1.0),
            SpeedOptions(entryMps = 0.0, gradeRadians = DoubleArray(101) { grade }),
        )
        assertEquals(sqrt(2 * 400.0 / (a - g * sin(grade))), uphill.seconds, 1e-9)
    }

    /**
     * A 300 m straight into a 30 m radius corner at 1 g, entered at 40 m/s, the brakes and the turn
     * each in full (no blend). The corner takes √(g · 30) = 17.15 m/s, so on the straight the speed
     * s metres before the corner is √(vc² + 2 g s) once braking, and what the drive gives before.
     * Resolution: the join's station reads half the corner's curvature, so braking may end one
     * station (2 m) late; one station of braking changes the speed by g·h/v.
     */
    @Test
    fun brakesForACornerWhereTheSumSays() {
        val spacing = 2.0
        val path = road(listOf(Piece(300.0), Piece(30.0 * PI / 2, 1 / 30.0)), spacing)
        val car = GgvEnvelope.flat(brakeG = 1.0, driveG = 0.3, lateralG = 1.0, blend = null)
        val profile = speedProfile(path, car, SpeedOptions(entryMps = 40.0))
        val corner = sqrt(g * 30.0)
        assertTrue(profile.feasible)
        assertEquals(corner, profile.speedsMps.last(), 1e-3)
        // The braking point: where the drive from 40 m/s meets the braking curve.
        // 40² + 2·0.3g·d = vc² + 2g·(300 − d)
        val brakeAt = (corner * corner + 2 * g * 300.0 - 40.0 * 40.0) / (2 * g * 1.3)
        val first = profile.limits.indexOfFirst { it == SpeedLimit.Brake }
        assertEquals(brakeAt, path.along[first], 2 * spacing)
        for (i in first until 150) {
            val closed = sqrt(corner * corner + 2 * g * (300.0 - path.along[i]))
            assertEquals(closed, profile.speedsMps[i], g * spacing / closed + 1e-6, "at ${path.along[i]} m")
        }
        // Before it, the drive from the entry speed.
        for (i in 0 until first - 1) {
            assertEquals(sqrt(40.0 * 40.0 + 2 * 0.3 * g * path.along[i]), profile.speedsMps[i], 1e-6)
        }
    }

    /** An entry speed the corner cannot take is said, by how much; the profile then starts at what fits. */
    @Test
    fun anEntryTooFastIsNotFeasible() {
        val arc = road(listOf(Piece(60.0, 1 / 30.0)))
        val car = GgvEnvelope.flat(1.0, 0.3, 1.0)
        val corner = sqrt(g * 30.0)
        val fast = speedProfile(arc, car, SpeedOptions(entryMps = 30.0))
        assertFalse(fast.feasible)
        assertEquals(30.0 - corner, fast.entryExcessMps, 1e-3)
        assertEquals(corner, fast.speedsMps.first(), 1e-3)
        assertTrue(speedProfile(arc, car, SpeedOptions(entryMps = corner - 1.0)).feasible)
        // Too fast for the braking left before the corner: 20 m of straight cannot take 40 m/s down to it.
        val short = road(listOf(Piece(20.0), Piece(60.0, 1 / 30.0)))
        val late = speedProfile(short, GgvEnvelope.flat(1.0, 0.3, 1.0, blend = null), SpeedOptions(entryMps = 40.0))
        assertFalse(late.feasible)
        assertTrue(late.entryExcessMps > 10.0)
        // And an exit speed asked for is kept.
        val slowOut = speedProfile(road(listOf(Piece(200.0))), car, SpeedOptions(entryMps = 30.0, exitMps = 10.0))
        assertEquals(10.0, slowOut.speedsMps.last(), 1e-9)
        assertTrue(slowOut.feasible)
    }

    /**
     * A lap of two 200 m straights and two half circles of 40 m, the brakes and the turn in full.
     * The corners run at vc = √(g · 40); each straight speeds up at 0.4 g for d = L·b/(a+b) and
     * brakes at 1 g for the rest, so T = 2 (π R / vc + (vp − vc)/a + (vp − vc)/b).
     * Resolution: each of the four joins may be read one station early or late, h / vc of time each.
     */
    @Test
    fun aLapOfStraightsAndHalfCircles() {
        val spacing = 2.0
        val radius = 40.0
        val straight = 200.0
        val half = Piece(PI * radius, 1 / radius)
        val path = road(listOf(Piece(straight), half, Piece(straight), half), spacing, closed = true)
        val a = 0.4 * g
        val profile = speedProfile(path, GgvEnvelope.flat(brakeG = 1.0, driveG = 0.4, lateralG = 1.0, blend = null))
        val corner = sqrt(g * radius)
        val peak = sqrt(corner * corner + 2 * a * straight * g / (a + g))
        val seconds = 2 * (PI * radius / corner + (peak - corner) / a + (peak - corner) / g)
        // The join stations read half the corner's curvature, so their arcs are a little short: under a millimetre.
        assertEquals(2 * straight + 2 * PI * radius, path.length, 1e-3)
        assertEquals(seconds, profile.seconds, 4 * spacing / corner)
        assertEquals(peak, profile.speedsMps.max(), g * spacing / peak)
        assertEquals(corner, profile.speedsMps.min(), 1e-3)
    }

    /** Braking while turning: the ellipse leaves less than both in full, a driver who never mixes them less again. */
    @Test
    fun theBlendCostsTime() {
        val path = road(listOf(Piece(200.0), Piece(40.0, 1 / 80.0), Piece(60.0, 1 / 25.0), Piece(200.0)))
        fun seconds(blend: Double?) =
            speedProfile(path, GgvEnvelope.flat(1.0, 0.4, 1.0, blend), SpeedOptions(entryMps = 30.0)).seconds
        val full = seconds(null)
        val ellipse = seconds(2.0)
        val never = seconds(1.0)
        assertTrue(full < ellipse && ellipse < never, "$full < $ellipse < $never")
        // Along and across together stay inside the ellipse at every station.
        val profile = speedProfile(path, GgvEnvelope.flat(1.0, 0.4, 1.0), SpeedOptions(entryMps = 30.0))
        for (i in 0 until path.size - 1) {
            val along = profile.alongMps2(i) / g
            val across = profile.acrossMps2(if (along < 0) path.next(i) else i) / g
            val limit = if (along < 0) 1.0 else 0.4
            assertTrue((along / limit) * (along / limit) + across * across <= 1.0 + 1e-6, "station $i: $along, $across")
        }
    }

    /** Limits are read between the speed bands, held outside them, and kept through JSON. */
    @Test
    fun theEnvelopeBySpeed() {
        fun band(kmh: Double, drive: Double, side: Double) = GgvBand(
            kmh, GgvLimit(1.0, manoeuvres = 4, spreadG = 0.05), GgvLimit(drive, LimitBasis.Assumed),
            GgvLimit(side, spreadG = 0.1), GgvLimit(side - 0.1),
        )
        val envelope = GgvEnvelope(listOf(band(60.0, 0.4, 1.0), band(120.0, 0.2, 0.9)), blend = null)
        assertEquals(0.3 * g, envelope.at(90 / 3.6).drive, 1e-9)
        assertEquals(0.95 * g, envelope.at(90 / 3.6).left, 1e-9)
        assertEquals(0.85 * g, envelope.at(90 / 3.6).right, 1e-9)
        assertEquals(0.4 * g, envelope.at(5.0).drive, 1e-9)
        assertEquals(0.2 * g, envelope.at(80.0).drive, 1e-9)
        assertTrue(envelope.at(20.0).blend.isInfinite())
        assertEquals(0.9 * g, envelope.cautious(1.0).at(60 / 3.6).left, 1e-9)
        assertEquals(0.95 * g, envelope.cautious(1.0).at(60 / 3.6).brake, 1e-9)
        assertTrue(envelope.known)
        val json = Json.encodeToString(GgvEnvelope.serializer(), envelope)
        assertEquals(envelope, Json.decodeFromString(GgvEnvelope.serializer(), json))
        val unknown = envelope.copy(bands = listOf(band(60.0, 0.4, 1.0).copy(left = GgvLimit(0.0, LimitBasis.Unknown))))
        assertFalse(unknown.known)
        // A side limit that falls with speed: the corner speed is where v²κ meets it.
        val falling = GgvEnvelope(listOf(band(0.0, 0.4, 1.2), band(200.0, 0.4, 0.6)))
        val v = speedProfile(circle(100.0), falling).speedsMps.first()
        assertTrue(abs(v * v / 100.0 - falling.at(v).left) < 1e-2)
    }

    /** A side limit that falls steeply with speed: the corner speed is under it, not near it. */
    @Test
    fun aSteeplyFallingSideLimitIsNotOvershot() {
        fun band(kmh: Double, side: Double) =
            GgvBand(kmh, GgvLimit(1.0), GgvLimit(0.3), GgvLimit(side), GgvLimit(side))
        val steep = GgvEnvelope(listOf(band(60.0, 1.0), band(70.0, 0.4)))
        val profile = speedProfile(circle(50.0), steep)
        val v = profile.speedsMps.first()
        // v²/50 = ay(v) with ay falling from 1.0 g at 60 km/h to 0.4 g at 70 km/h: 18.18 m/s.
        assertEquals(18.177, v, 0.01)
        for (i in 0 until profile.path.size) {
            val limit = steep.at(profile.speedsMps[i]).left
            assertTrue(abs(profile.acrossMps2(i)) <= limit + 1e-3, "station $i")
        }
    }

    /** Drag over drive at the corner's speed: the lap settles where the car can hold it, or has no time. */
    @Test
    fun aLapTheDriveCannotHoldAtTheCornersSpeed() {
        fun band(kmh: Double, drive: Double) =
            GgvBand(kmh, GgvLimit(1.0), GgvLimit(drive), GgvLimit(0.8), GgvLimit(0.8))
        // Drive from 0.3 g standing to -0.1 g at 72 km/h: nothing left at 54 km/h.
        val weak = GgvEnvelope(listOf(band(0.0, 0.3), band(72.0, -0.1)))
        val profile = speedProfile(circle(50.0), weak)
        assertTrue(profile.feasible)
        for (i in 0 until profile.path.size) {
            val at = weak.at(profile.speedsMps[i])
            assertTrue(profile.alongMps2(i) <= max(0.0, at.drive) + 0.05, "station $i: ${profile.alongMps2(i)}")
        }
        // No faster anywhere than the speed where drive and drag are level.
        assertTrue(profile.speedsMps.max() <= 54 / 3.6 + 0.05, "top ${profile.speedsMps.max()}")
    }
}
