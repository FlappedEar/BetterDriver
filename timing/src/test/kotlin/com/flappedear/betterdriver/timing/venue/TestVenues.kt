@file:Suppress("MagicNumber") // Test geometry.

package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.Xy
import java.util.Random
import kotlin.math.ceil

/** One moment of a simulated drive: where the car really is. */
data class Truth(val tMicros: Long, val xy: Xy, val edge: DirectedEdge, val alongMeters: Double)

/**
 * Made-up venues for the tests of the venue package and the [LayoutMatcher] (FBBD-511), and a driver
 * for them. Nothing here is a real place: the origin is an invented point.
 */
object TestVenues {
    val origin = GeoPoint(10.0, 10.0)

    private val testSource = VenueSource(VenueSourceKind.Test, "made up", null, 0, 0.1, 0.5)

    /**
     * Two layouts with a shared start. The straight "S" runs from node A to node B. From B the car
     * goes back to A either round the short link "K" (it turns off to the left) or round the long
     * loop "L" (straight on). "P" is the pit exit: one way, from the dead end P0 onto B, beside the
     * straight. "L" has a stretch that may hide a chicane ([chicaneFrom]..[chicaneTo]).
     */
    fun fork(name: String = "Fork"): VenuePackage = VenuePackage(
        id = "fork",
        name = name,
        origin = origin,
        sources = listOf(testSource),
        nodes = listOf(VenueNode("A", 0.0, 0.0), VenueNode("B", 400.0, 0.0), VenueNode("P0", 100.0, -20.0)),
        corridors = listOf(
            corridor("S", "A", "B", listOf(Xy(0.0, 0.0), Xy(400.0, 0.0)), left = 6.0, right = 4.0),
            corridor(
                "K", "B", "A",
                listOf(
                    Xy(400.0, 0.0), Xy(450.0, 20.0), Xy(480.0, 80.0), Xy(440.0, 130.0), Xy(-40.0, 130.0),
                    Xy(-80.0, 80.0), Xy(-50.0, 20.0), Xy(0.0, 0.0),
                ),
                kind = CorridorKind.Link,
            ),
            corridor(
                "L", "B", "A",
                listOf(
                    Xy(400.0, 0.0), Xy(600.0, 0.0), Xy(700.0, 100.0), Xy(600.0, 300.0), Xy(-200.0, 300.0),
                    Xy(-300.0, 100.0), Xy(-200.0, 0.0), Xy(0.0, 0.0),
                ),
            ),
            corridor(
                "P", "P0", "B",
                listOf(Xy(100.0, -20.0), Xy(300.0, -20.0), Xy(360.0, -8.0), Xy(400.0, 0.0)),
                left = 3.0, right = 3.0, kind = CorridorKind.Pit, directions = CorridorDirections.Forward,
            ),
        ),
        uncertain = listOf(UncertainZone("L", chicaneFrom, chicaneTo, UncertainKind.PossibleChicane, "trees")),
        createdUtcMillis = 1,
    )

    const val chicaneFrom = 300.0
    const val chicaneTo = 360.0

    /**
     * Two strands side by side. From B the strands "P1" and "P2" run 6 m apart for about 300 m, then
     * "P2" swings out on a wider loop; both come back to A, and "S" is the straight from A to B.
     */
    fun strands(): VenuePackage = VenuePackage(
        id = "strands",
        name = "Strands",
        origin = origin,
        sources = listOf(testSource),
        nodes = listOf(VenueNode("A", 0.0, 0.0), VenueNode("B", 300.0, 0.0)),
        corridors = listOf(
            corridor("S", "A", "B", listOf(Xy(0.0, 0.0), Xy(300.0, 0.0))),
            corridor(
                "P1", "B", "A",
                listOf(
                    Xy(300.0, 0.0), Xy(700.0, 0.0), Xy(800.0, 100.0), Xy(700.0, 200.0), Xy(-100.0, 200.0),
                    Xy(-200.0, 100.0), Xy(-100.0, 0.0), Xy(0.0, 0.0),
                ),
            ),
            corridor(
                "P2", "B", "A",
                listOf(
                    Xy(300.0, 0.0), Xy(340.0, 0.0), Xy(380.0, -6.0), Xy(700.0, -6.0), Xy(900.0, -100.0),
                    Xy(1000.0, 100.0), Xy(850.0, 320.0), Xy(-250.0, 320.0), Xy(-350.0, 100.0), Xy(-250.0, 0.0),
                    Xy(0.0, 0.0),
                ),
            ),
        ),
    )

    @Suppress("LongParameterList") // A corridor has that many parts.
    fun corridor(
        id: String,
        from: String,
        to: String,
        waypoints: List<Xy>,
        left: Double = 5.0,
        right: Double = 5.0,
        kind: CorridorKind = CorridorKind.Track,
        directions: CorridorDirections = CorridorDirections.Both,
    ): VenueCorridor {
        val stations = resampled(rounded(waypoints), 4.0)
        return VenueCorridor(
            id = id,
            fromNode = from,
            toNode = to,
            xs = stations.map { it.x },
            ys = stations.map { it.y },
            left = stations.map { left },
            right = stations.map { right },
            edgeBasis = EdgeBasis.Image,
            accuracyMeters = 0.5,
            kind = kind,
            directions = directions,
        )
    }

    /** Corners cut three times (Chaikin), the two ends kept. */
    private fun rounded(points: List<Xy>): List<Xy> {
        var line = points
        repeat(3) {
            val cut = ArrayList<Xy>()
            cut.add(line.first())
            for (i in 0 until line.size - 1) {
                cut.add(line[i] * 0.75 + line[i + 1] * 0.25)
                cut.add(line[i] * 0.25 + line[i + 1] * 0.75)
            }
            cut.add(line.last())
            line = cut
        }
        return line
    }

    /** Points about [step] metres apart along [line], the two ends kept. */
    private fun resampled(line: List<Xy>, step: Double): List<Xy> {
        val along = line.indices.runningFold(0.0) { s, i -> if (i == 0) 0.0 else s + (line[i] - line[i - 1]).length() }
            .drop(1)
        val count = ceil(along.last() / step).toInt()
        return (0..count).map { k ->
            val s = along.last() * k / count
            val i = along.indexOfLast { it <= s }.coerceAtMost(line.size - 2)
            val f = if (along[i + 1] > along[i]) (s - along[i]) / (along[i + 1] - along[i]) else 0.0
            line[i] + (line[i + 1] - line[i]) * f
        }
    }

    /**
     * Drives [route] at [speedMps], a position every 1/[hz] s, [lateral] metres left of the centre
     * line (by edge and metres along it). Starts [startAlong] metres along the first edge, at time
     * [startMicros].
     */
    @Suppress("LongParameterList") // A drive has that many sides to it.
    fun drive(
        graph: VenueGraph,
        route: List<DirectedEdge>,
        speedMps: Double = 30.0,
        hz: Double = 10.0,
        startAlong: Double = 0.0,
        startMicros: Long = 0,
        lateral: (DirectedEdge, Double) -> Double = { _, _ -> 0.0 },
    ): List<Truth> {
        val out = ArrayList<Truth>()
        var driven = startAlong
        var before = 0.0
        var n = 0
        for (edge in route) {
            val geometry = graph.geometry(edge)
            while (driven - before < geometry.lengthMeters) {
                val along = driven - before
                val ahead = geometry.pointAt(along + 0.5) - geometry.pointAt(along - 0.5)
                val heading = ahead * (1 / ahead.length())
                val xy = geometry.pointAt(along) + Xy(-heading.y, heading.x) * lateral(edge, along)
                out.add(Truth(startMicros + (n * 1e6 / hz).toLong(), xy, edge, along))
                n++
                driven = startAlong + n * speedMps / hz
            }
            before += geometry.lengthMeters
        }
        return out
    }

    /** The fixes of [truth] with independent noise of [sigma] metres east and north from [seed]. */
    fun fixes(
        graph: VenueGraph,
        truth: List<Truth>,
        sigma: Double = 0.0,
        seed: Long = 1,
        accuracy: Double? = null,
    ): List<VenueFix> {
        val random = Random(seed)
        return truth.map {
            val noisy = it.xy + Xy(random.nextGaussian() * sigma, random.nextGaussian() * sigma)
            val geo = graph.frame.toGeo(noisy)
            VenueFix(it.tMicros, geo.lat, geo.lon, accuracyMeters = accuracy)
        }
    }

    fun route(vararg edges: String): List<DirectedEdge> = edges.map { DirectedEdge(it.dropLast(1), it.endsWith(">")) }

    fun layout(vararg edges: String): VenueLayout = VenueLayout.of(route(*edges))
}
