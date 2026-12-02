@file:Suppress("MagicNumber") // A made-up right-left and the drivers who drive it.

// JVM tests only: the searches on this fixture take minutes on the iOS simulator's debug build of the core.

package com.flappedear.betterdriver.analysis.sim

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A made-up stretch for the line search (FBBD-513): a 200 m straight, a right of 40 m radius through
 * 60°, 30 m straight, a left of 40 m through 60°, a 400 m straight and a right of 30 m through 90°.
 * The road is 12 m wide. Stations every 2 m; the marks are station numbers.
 */
object RightLeft {
    private val arc = 40.0 * PI / 3
    private val pieces = listOf(
        Piece(200.0), Piece(arc, -1 / 40.0), Piece(30.0), Piece(arc, 1 / 40.0), Piece(400.0),
        Piece(30.0 * PI / 2, -1 / 30.0), Piece(40.0),
    )
    val centre: SimPath = road(pieces)
    val corridor = Corridor(centre, DoubleArray(centre.size) { 6.0 }, DoubleArray(centre.size) { 6.0 })

    private fun stationAt(meters: Double) = centre.along.indexOfFirst { it >= meters - 1e-6 }
    val rightStart = stationAt(200.0)
    val rightEnd = stationAt(200.0 + arc)
    val leftStart = stationAt(230.0 + arc)
    val leftEnd = stationAt(230.0 + 2 * arc)
    val lastCorner = stationAt(630.0 + 2 * arc + 30.0 * PI / 4)

    /** The line may change from 100 m before the right to 120 m after the left; timed to mid last corner. */
    val span = SearchSpan(stationAt(100.0), leftEnd + 60, lastCorner)

    /** The car as it really is, and the share of its limits the driver uses. */
    val trueCar = GgvEnvelope.flat(brakeG = 1.0, driveG = 0.35, lateralG = 1.05)
    const val DriverShare = 0.9

    /** What the driver has shown the car can do: the limits a study may plan with. */
    val shownCar: CarLimits = trueCar.scaled(DriverShare)

    /** Where a car's middle may go: 1.5 m in from each edge. */
    val room: LineRoom = corridor.room(1.5)

    /**
     * A sound line: what the search itself finds from the centre line for this car, searched twice
     * over. It stays to the right after the right-hander and turns into the left late and wide.
     */
    val sound: DoubleArray by lazy {
        val zero = DoubleArray(centre.size)
        val wide = SearchSpan(span.from - 40, span.gate + 20, span.horizon)
        // Searched in a little less room than there is, then smoothed over 20 m either side: a
        // driver's hands, not a search's steps.
        val inner = corridor.room(2.2)
        val first = LineSearch(corridor, wide, shownCar, 38.0, inner, zero).best().offsets
        corridor.smoothed(LineSearch(corridor, wide, shownCar, 38.0, inner, first).best().offsets, 5)
    }

    /** Between the two corners. */
    val link = (rightEnd + leftStart) / 2

    /**
     * The mistake, the same on every lap: out of the right he lets the car run [MistakeMeters] to
     * the left, as after a corner that stands alone, and so meets the left from its inside.
     */
    val mistake = LineBump(link - 3, 16, MistakeMeters)
    const val MistakeMeters = 3.5
    val mistaken: DoubleArray by lazy {
        val line = DoubleArray(centre.size) { sound[it] + mistake.at(it) }
        line.also { require(room.holds(it)) { "the mistake stays on the road" } }
    }

    /**
     * [count] passes of a driver on [offsets], driving [car] at [share] of its limits, each placed
     * within [noiseMeters] of the line. The error is what a receiver's and a driver's are: the same
     * for a whole pass plus a slow wander along it, not a new one at every station. A fixed
     * pseudo-random sequence, so every run is the same.
     */
    /**
     * The time a driver at [share] of [car]'s limits takes over the whole stretch on [offsets]: the
     * line as it lies, every station of it, with nothing of the search in it.
     */
    fun driven(offsets: DoubleArray, car: CarLimits = trueCar, share: Double = DriverShare): Double =
        speedProfile(corridor.line(offsets), car.scaled(share), SpeedOptions(entryMps = 38.0)).seconds

    fun passes(
        offsets: DoubleArray,
        car: CarLimits,
        share: Double,
        count: Int,
        noiseMeters: Double = 0.15,
    ): List<CorridorPass> {
        var seed = 12345L
        fun unit(): Double {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            return (seed ushr 11).toDouble() / (1L shl 53)
        }
        return (0 until count).map { lap ->
            // Each lap a little slower or faster and a little off the line.
            val pace = share * (1 + (lap % 3 - 1) * 0.01)
            val entry = SpeedOptions(entryMps = 38.0 * pace / share)
            val profile = speedProfile(corridor.line(offsets), car.scaled(pace), entry)
            val whole = (unit() - 0.5) * noiseMeters
            val phase = unit() * 2 * PI
            val wander = DoubleArray(centre.size) {
                whole + noiseMeters / 2 * sin(2 * PI * centre.along[it] / 150.0 + phase)
            }
            CorridorPass(DoubleArray(centre.size) { offsets[it] + wander[it] }, profile.speedsMps, profile.timesSeconds)
        }
    }
}
