@file:Suppress("MatchingDeclarationName") // The file is the making; its options are one class of it.

package com.flappedear.betterdriver.timing.venue.map

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.EdgeBasis
import com.flappedear.betterdriver.timing.venue.VenueCorridor
import com.flappedear.betterdriver.timing.venue.VenueNode
import com.flappedear.betterdriver.timing.venue.VenuePackage
import com.flappedear.betterdriver.timing.venue.VenueSource
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * How a venue is made from driven laps (FBBD-521). Stations [stationMeters] apart along the centre
 * lap, smoothed over [smoothStations] either side. A lap counts when at least [minLaps] do, and a
 * lap whose middle point is more than [maxApartMeters] / 2 from the centre lap, or a point further
 * than [maxApartMeters], is left out: positions in another frame, or a car off the track. Each edge
 * is the widest the car's middle was to that side within [spreadStations] stations either way, plus
 * [beyondMeters] (half a car and a kerb): the car's middle is never on the edge itself. Each point
 * of a lap is matched to the nearest station within [searchStations] of the last point's.
 */
@Suppress("LongParameterList") // Each is one setting of the making.
class DrivenMapOptions(
    val stationMeters: Double = 2.0,
    val smoothStations: Int = 3,
    val minLaps: Int = 3,
    val maxApartMeters: Double = 20.0,
    val spreadStations: Int = 2,
    val beyondMeters: Double = 1.5,
    val searchStations: Int = 40,
)

/**
 * The venue of the laps driven there (FBBD-521), for a place with no image to read its edges from,
 * such as a sim track. [centre] is one lap once round (the fastest serves) in the venue's metres
 * around [origin]; it is the corridors' centre line. [laps] are every lap driven there, [centre]
 * among them or not, in the same metres. The edges are the widest the car has been seen to drive
 * ([EdgeBasis.Driven]): a line found inside them is one the car has driven every part of, on some
 * lap, and never one beyond them.
 *
 * Null when [centre] is no lap or fewer than [DrivenMapOptions.minLaps] laps fit it.
 */
@Suppress("LongParameterList", "ReturnCount") // A venue's name and place, its laps; too few laps is no map.
fun venueFromLaps(
    id: String,
    name: String,
    origin: GeoPoint,
    centre: List<Xy>,
    laps: List<List<Xy>>,
    source: VenueSource,
    options: DrivenMapOptions = DrivenMapOptions(),
): VenuePackage? {
    val even = evenLoop(centre, options.stationMeters) ?: return null
    val line = smoothLoop(even, options.smoothStations)
    val n = line.size
    val normals = List(n) { normalAt(line, it) }
    val left = DoubleArray(n)
    val right = DoubleArray(n)
    var used = 0
    for (lap in laps) {
        val offsets = offsetsOf(lap, line, normals, options) ?: continue
        used++
        for ((i, off) in offsets) {
            if (off > left[i]) left[i] = off
            if (-off > right[i]) right[i] = -off
        }
    }
    if (used < options.minLaps) return null
    // An edge does not jump from station to station: the widest nearby, then half a car and a kerb beyond.
    fun wide(of: DoubleArray) = List(n) { i ->
        (-options.spreadStations..options.spreadStations).maxOf { of[(i + it + n) % n] } + options.beyondMeters
    }
    val l = wide(left)
    val r = wide(right)
    val split = n / 2
    fun corridor(cid: String, from: String, to: String, stations: List<Int>) = VenueCorridor(
        id = cid, fromNode = from, toNode = to,
        xs = stations.map { line[it % n].x }, ys = stations.map { line[it % n].y },
        left = stations.map { l[it % n] }, right = stations.map { r[it % n] },
        edgeBasis = EdgeBasis.Driven,
        accuracyMeters = source.accuracyMeters,
    )
    return VenuePackage(
        id = id, name = name, origin = origin, sources = listOf(source),
        nodes = listOf(VenueNode("N1", line[0].x, line[0].y), VenueNode("N2", line[split].x, line[split].y)),
        corridors = listOf(
            corridor("A", "N1", "N2", (0..split).toList()),
            corridor("B", "N2", "N1", (split..n).toList()),
        ),
        createdUtcMillis = source.fetchedUtcMillis,
    )
}

/** Unit normal to the left of [line] at station [i], from its neighbours. */
private fun normalAt(line: List<Xy>, i: Int): Xy {
    val n = line.size
    val a = line[(i - 1 + n) % n]
    val b = line[(i + 1) % n]
    val d = hypot(b.x - a.x, b.y - a.y).coerceAtLeast(MinChord)
    return Xy(-(b.y - a.y) / d, (b.x - a.x) / d)
}

/**
 * The station of [line] nearest each point of [lap] and the point's offset across it, left
 * positive; null when the lap does not follow the line. Each point is looked for near the last
 * one's station, so a lap is followed round in order and never matched to the other side of a
 * hairpin.
 */
@Suppress("ReturnCount") // Each way a lap fails to fit is no lap.
private fun offsetsOf(
    lap: List<Xy>,
    line: List<Xy>,
    normals: List<Xy>,
    options: DrivenMapOptions,
): List<Pair<Int, Double>>? {
    if (lap.size < 2) return null
    val n = line.size
    fun dist(p: Xy, i: Int) = hypot(p.x - line[i].x, p.y - line[i].y)
    var at = (0 until n).minBy { dist(lap[0], it) }
    val out = ArrayList<Pair<Int, Double>>(lap.size)
    val apart = ArrayList<Double>(lap.size)
    for (p in dense(lap, options.stationMeters / 2)) {
        var best = at
        var bestD = dist(p, at)
        // Never further than half the loop either way: a short loop is searched once round, not past itself.
        val reach = minOf(options.searchStations, n / 2)
        for (k in -reach..reach) {
            val i = ((at + k) % n + n) % n
            val d = dist(p, i)
            if (d < bestD) {
                best = i
                bestD = d
            }
        }
        at = best
        apart += bestD
        if (bestD <= options.maxApartMeters) {
            val nrm = normals[best]
            out += best to ((p.x - line[best].x) * nrm.x + (p.y - line[best].y) * nrm.y)
        }
    }
    val middle = apart.sorted()[apart.size / 2]
    if (middle > options.maxApartMeters / 2) return null
    // Round most of the line, not a part of it.
    if (out.map { it.first }.toSet().size < n * MinCoveredShare) return null
    return out
}

/** [lap] with points added between its own, so that no two are more than [spacing] apart. */
private fun dense(lap: List<Xy>, spacing: Double): List<Xy> = buildList {
    add(lap[0])
    for (k in 1 until lap.size) {
        val a = lap[k - 1]
        val b = lap[k]
        val parts = ceil(hypot(b.x - a.x, b.y - a.y) / spacing).toInt().coerceIn(1, MaxParts)
        for (j in 1..parts) add(Xy(a.x + (b.x - a.x) * j / parts, a.y + (b.y - a.y) * j / parts))
    }
}

private const val MaxParts = 100
private const val MinChord = 1e-6
private const val MinCoveredShare = 0.9
