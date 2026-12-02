@file:Suppress("MagicNumber") // A made-up venue and the drivers on it.

// JVM tests only: the searches on this fixture take minutes on the iOS simulator's debug build of the core.

package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.analysis.sim.CarLimits
import com.flappedear.betterdriver.analysis.sim.GgvEnvelope
import com.flappedear.betterdriver.analysis.sim.LineBump
import com.flappedear.betterdriver.analysis.sim.LineSearchOptions
import com.flappedear.betterdriver.analysis.sim.SimPath
import com.flappedear.betterdriver.analysis.sim.StudyOptions
import com.flappedear.betterdriver.analysis.sim.scaled
import com.flappedear.betterdriver.analysis.sim.speedProfile
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.DirectedEdge
import com.flappedear.betterdriver.timing.venue.EdgeBasis
import com.flappedear.betterdriver.timing.venue.VenueLayout
import com.flappedear.betterdriver.timing.venue.UncertainKind
import com.flappedear.betterdriver.timing.venue.UncertainZone
import com.flappedear.betterdriver.timing.venue.VenueCorridor
import com.flappedear.betterdriver.timing.venue.VenueGraph
import com.flappedear.betterdriver.timing.venue.VenueNode
import com.flappedear.betterdriver.timing.venue.VenuePackage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** One fix of a made-up drive. */
class TestFix(val tMicros: Long, val lat: Double, val lon: Double, val speedMps: Double)

/**
 * A made-up venue for the model coach (FBBD-514): one lap of two straights, each with a right-left
 * in it, joined by two half circles; 12 m wide, in two corridors. Invented coordinates.
 */
object ModelTrack {
    private val origin = GeoPoint(10.0, 10.0)
    private val frame = LocalFrame(origin)

    /** Pieces as (metres, curvature); the lap closes on itself. */
    private val half: List<Pair<Double, Double>> = listOf(
        150.0 to 0.0, 40.0 * PI / 3 to -1 / 40.0, 30.0 to 0.0, 40.0 * PI / 3 to 1 / 40.0, 250.0 to 0.0,
        50.0 * PI to 1 / 50.0,
    )

    private fun points(): List<List<Xy>> {
        var x = 0.0
        var y = 0.0
        var heading = 0.0
        val halves = mutableListOf<List<Xy>>()
        repeat(2) {
            val pts = mutableListOf(Xy(x, y))
            for ((meters, k) in half) {
                val steps = (meters / 4.0).toInt().coerceAtLeast(1)
                val ds = meters / steps
                repeat(steps) {
                    if (k == 0.0) {
                        x += ds * cos(heading)
                        y += ds * sin(heading)
                    } else {
                        val turned = heading + k * ds
                        x += (sin(turned) - sin(heading)) / k
                        y -= (cos(turned) - cos(heading)) / k
                        heading = turned
                    }
                    pts += Xy(x, y)
                }
            }
            halves += pts
        }
        // The lap closes: the second half ends where the first began.
        val last = halves[1].toMutableList()
        last[last.size - 1] = Xy(0.0, 0.0)
        return listOf(halves[0], last)
    }

    fun venue(uncertain: List<UncertainZone> = emptyList()): VenuePackage {
        val (a, b) = points()
        fun corridor(id: String, from: String, to: String, pts: List<Xy>) = VenueCorridor(
            id, from, to, pts.map { it.x }, pts.map { it.y }, pts.map { 6.0 }, pts.map { 6.0 },
            EdgeBasis.Image, accuracyMeters = 0.5,
        )
        return VenuePackage(
            id = "model-test", name = "Model test", origin = origin,
            nodes = listOf(VenueNode("N1", a.first().x, a.first().y), VenueNode("N2", a.last().x, a.last().y)),
            corridors = listOf(corridor("A", "N1", "N2", a), corridor("B", "N2", "N1", b)),
            uncertain = uncertain,
        )
    }

    /** A cone chicane somewhere in the first right-left: the map cannot tell how wide the road is there. */
    val chicane = UncertainZone("A", 160.0, 200.0, UncertainKind.PossibleChicane)

    val layout: VenueLayout = VenueLayout.of(listOf(DirectedEdge("A", true), DirectedEdge("B", true)))

    /** The lap as the coach builds it: the stations a driver's line is given at. */
    val lap: ModelLap by lazy { ModelLap.of(VenueGraph(venue()), layout)!! }

    val trueCar = GgvEnvelope.flat(brakeG = 1.0, driveG = 0.35, lateralG = 1.05)
    val shownCar: CarLimits = trueCar.scaled(0.9)

    /** The car model every test plans with: what the driver has shown. */
    val cars = CarModelSource { CarModel(shownCar, "test-1", known = true) }

    /** A lighter search than the app's, so a test's laps are worked out in seconds. */
    val options = ModelOptions(
        study = StudyOptions(
            search = LineSearchOptions(
                spacingMeters = 20.0, halfWidthsMeters = listOf(24.0, 40.0), stepsMeters = listOf(1.0, 0.5),
            ),
        ),
    )

    /** The centre line all round. */
    fun centre() = DoubleArray(lap.corridor.size)

    /** [line] with [task]'s change made, [share] of it. */
    fun with(line: DoubleArray, task: ModelTask, share: Double = 1.0): DoubleArray {
        val n = lap.corridor.size
        val at = lap.complexes[task.complex].firstStation + task.station
        val bump = LineBump(at, task.halfStations, task.meters * share)
        return DoubleArray(n) { i ->
            // The change may lie across the start.
            line[i] + bump.at(i) + bump.at(i + n) + bump.at(i - n)
        }
    }

    /**
     * The fixes of one lap on [line] at 20 Hz from the lap's first station, the clock starting at
     * [startMicros]; the driver uses [pace] of the true car's limits. Fixes inside [drop] (seconds
     * into the lap) are lost.
     */
    fun drive(
        line: DoubleArray,
        startMicros: Long,
        pace: Double = 0.9,
        drop: ClosedFloatingPointRange<Double>? = null,
    ): List<TestFix> {
        val path = carPath(line)
        val profile = speedProfile(path, trueCar.scaled(pace))
        val n = path.size
        val fixes = mutableListOf<TestFix>()
        var now = 0.0
        var i = 0
        while (now < profile.seconds) {
            while (i < n - 1 && profile.timesSeconds[i + 1] <= now) i++
            val j = (i + 1) % n
            val end = if (i == n - 1) profile.seconds else profile.timesSeconds[i + 1]
            val share = (now - profile.timesSeconds[i]) / (end - profile.timesSeconds[i])
            if (drop == null || now !in drop) {
                val p = Xy(path.x[i] + (path.x[j] - path.x[i]) * share, path.y[i] + (path.y[j] - path.y[i]) * share)
                val geo = frame.toGeo(p)
                val speed = profile.speedsMps[i] + (profile.speedsMps[j] - profile.speedsMps[i]) * share
                fixes += TestFix(startMicros + (now * 1e6).toLong(), geo.lat, geo.lon, speed)
            }
            now += 0.05
        }
        return fixes
    }

    /** How long one lap on [line] takes at [pace]. */
    fun lapMicros(line: DoubleArray, pace: Double = 0.9): Long =
        (speedProfile(carPath(line), trueCar.scaled(pace)).seconds * 1e6).toLong()

    /** [line] as a car drives it: no bend shorter than the car (the map's stations are corners of a polygon). */
    private fun carPath(line: DoubleArray): SimPath {
        val raw = lap.corridor.line(line)
        val n = raw.size
        fun once(of: DoubleArray) = DoubleArray(n) { i -> (-2..2).sumOf { of[(i + it + n) % n] } / 5 }
        return SimPath(once(once(raw.x)), once(once(raw.y)), closed = true)
    }
}

/**
 * A session on [ModelTrack]: a coach, and a driver who each lap drives the line [next] gives him
 * (from the task open as the lap starts). [live]: answers come back from "another thread" a few
 * seconds after they were asked for, as in the app; otherwise at once, as in replay.
 */
class ModelSession(
    private val live: Boolean = false,
    speak: Boolean = false,
    venue: VenuePackage = ModelTrack.venue(),
    private val answers: Boolean = true,
    private val voiceBusy: Boolean = false,
) {
    val events = mutableListOf<String>()
    val cues = mutableListOf<ModelCue>()
    private val waiting = mutableListOf<Pair<Long, ModelAnswer>>()
    private var clock = 0L
    val coach: ModelCoach = ModelCoach(venue, ModelTrack.options, speak) { job ->
        val answer = runModelJob(job, ModelTrack.cars, ModelTrack.options)
        if (!answers) return@ModelCoach
        if (live) waiting += (job.tMicros + 4_000_000) to answer else deliver(answer)
    }

    private fun deliver(answer: ModelAnswer) = coach.deliver(answer)

    private var driven = 0

    /** [count] laps, each on the line [line] gives for the task open as it starts (null: none). */
    fun laps(count: Int, line: (ModelTask?) -> DoubleArray = { ModelTrack.centre() }) {
        repeat(count) { lap(line(coach.task)) }
    }

    /** Laps on the centre line until a task is open; it. */
    fun untilTask(most: Int = 8): ModelTask {
        repeat(most) { if (coach.task == null) lap(ModelTrack.centre()) }
        return checkNotNull(coach.task) { events.joinToString("\n") }
    }

    /** One lap on [line]; without a [pace] of its own, a hundredth slower or faster from lap to lap. */
    fun lap(
        line: DoubleArray,
        pace: Double = 0.9 * (1 + (driven % 3 - 1) * 0.005),
        drop: ClosedFloatingPointRange<Double>? = null,
    ) {
        driven++
        for (fix in ModelTrack.drive(line, clock, pace, drop)) {
            waiting.filter { it.first <= fix.tMicros }.forEach { coach.deliver(it.second) }
            waiting.removeAll { it.first <= fix.tMicros }
            val out = coach.fix(fix.tMicros, fix.lat, fix.lon, fix.speedMps, voiceFree = !voiceBusy)
            out.events.forEach { events += "${it.tMicros} ${it.text}" }
            out.cue?.let { cues += it }
        }
        clock += ModelTrack.lapMicros(line, pace)
    }

    /** [seconds] parked 2 km from the venue, a fix a second: a tow to the box, a reset (FBBD-525). */
    fun offVenue(seconds: Int) {
        repeat(seconds) {
            clock += 1_000_000
            val out = coach.fix(clock, 10.02, 10.02, 0.0, voiceFree = !voiceBusy)
            out.events.forEach { events += "${it.tMicros} ${it.text}" }
        }
        clock += 1_000_000
    }

    fun conditions(key: String) {
        coach.conditions(key, clock).forEach { events += "${it.tMicros} ${it.text}" }
    }

    fun texts(containing: String): List<String> = events.filter { containing in it }
}
