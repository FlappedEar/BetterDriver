package com.flappedear.betterdriver.timing.venue.map

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.EdgeBasis
import com.flappedear.betterdriver.timing.venue.UncertainKind
import com.flappedear.betterdriver.timing.venue.UncertainZone
import com.flappedear.betterdriver.timing.venue.VenueCorridor
import com.flappedear.betterdriver.timing.venue.VenueNode
import com.flappedear.betterdriver.timing.venue.VenuePackage
import com.flappedear.betterdriver.timing.venue.VenueSource
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How a track's edges are read from an image along a driven line (FBBD-515). Stations
 * [stationMeters] apart. A pixel is track when each of its colours is within [colourTolerance]
 * (of 255) of the track's own colour there, which is the middle colour under the driven line
 * [shadeMeters] either way: tarmac changes shade round a lap and from one image to the next. An
 * edge is where [edgeRunMeters] in a row are not track, looked for up to [maxHalfWidthMeters] out;
 * a painted line or a seam narrower than that is still track.
 */
@Suppress("LongParameterList") // Each is one setting of the reading.
class TraceMapOptions(
    val stationMeters: Double = 2.0,
    val colourTolerance: Int = 30,
    val shadeMeters: Double = 40.0,
    val edgeRunMeters: Double = 1.0,
    val maxHalfWidthMeters: Double = 25.0,
    val smoothStations: Int = 3,
    val minZoneMeters: Double = 6.0,
)

/**
 * The venue of one lap, its edges read from [raster] along [trace], a lap driven there once round
 * in the venue's metres (the calm first lap serves). The driven line only says where to look: the
 * centre line is put midway between the edges found, and the widths are the image's, not the
 * width that was driven. Where the image shows no edge within reach (a paddock, a run-off of the
 * same tarmac) the stretch is marked [UncertainKind.WidthUnknown] and where the driven line itself
 * is not on anything that looks like the track (trees, a bridge, a deep shadow)
 * [UncertainKind.Unreadable]; both keep the widths of the nearest stretch that could be read.
 *
 * One lap gives one loop in two corridors. A layout driven later that leaves this loop is a new
 * trace and a new package for now; joining them into one graph is not done here.
 *
 * Null when the trace is no lap or under a fifth of it can be read.
 */
// A venue's name and place, the image and the line; no lap or no reading is no map.
@Suppress("LongParameterList", "ReturnCount")
fun venueFromTrace(
    id: String,
    name: String,
    origin: GeoPoint,
    raster: VenueRaster,
    trace: List<Xy>,
    source: VenueSource,
    options: TraceMapOptions = TraceMapOptions(),
): VenuePackage? {
    val driven = evenLoop(trace, options.stationMeters) ?: return null
    var reading = EdgeReader(raster, driven, options).read()
    // Once more from the middle of what was found: the driven line cuts corners, the middle does not.
    val centred = reading.centre().let { smoothLoop(it, options.smoothStations) }
    reading = EdgeReader(raster, centred, options).read()
    val readable = reading.left.indices.count { reading.known[it] }
    if (readable < reading.left.size * MinReadableShare) return null
    val line = smoothLoop(reading.centre(), options.smoothStations)
    val half = reading.halfWidths()
    val n = line.size
    val split = n / 2
    fun corridor(cid: String, from: String, to: String, stations: List<Int>) = VenueCorridor(
        id = cid, fromNode = from, toNode = to,
        xs = stations.map { line[it % n].x }, ys = stations.map { line[it % n].y },
        left = stations.map { half.first[it % n] }, right = stations.map { half.second[it % n] },
        edgeBasis = EdgeBasis.Image,
        // A pixel's size and how well the image is placed on the ground, together.
        accuracyMeters = sqrt(raster.metersPerPixel.squared() + source.accuracyMeters.squared()),
    )
    val a = corridor("A", "N1", "N2", (0..split).toList())
    val b = corridor("B", "N2", "N1", (split..n).toList())
    val zones = zones(reading, "A", 0, split, options) + zones(reading, "B", split, n, options)
    return VenuePackage(
        id = id, name = name, origin = origin, sources = listOf(source),
        nodes = listOf(VenueNode("N1", line[0].x, line[0].y), VenueNode("N2", line[split].x, line[split].y)),
        corridors = listOf(a, b), uncertain = zones, createdUtcMillis = source.fetchedUtcMillis,
    )
}

/** What was read at each station of a loop: metres to each edge, and whether that could be read. */
internal class EdgeReading(
    val line: List<Xy>,
    val left: DoubleArray,
    val right: DoubleArray,
    /** An edge was found on both sides. */
    val known: BooleanArray,
    /** The line itself is on the track's colour. */
    val onTrack: BooleanArray,
) {
    private fun normal(i: Int): Xy {
        val n = line.size
        val a = line[(i - 1 + n) % n]
        val b = line[(i + 1) % n]
        val d = hypot(b.x - a.x, b.y - a.y).coerceAtLeast(MinChord)
        return Xy(-(b.y - a.y) / d, (b.x - a.x) / d)
    }

    /** The middle between the edges where both were found; the line itself elsewhere. */
    fun centre(): List<Xy> = line.indices.map { i ->
        val shift = if (known[i]) (left[i] - right[i]) / 2 else 0.0
        val nrm = normal(i)
        Xy(line[i].x + nrm.x * shift, line[i].y + nrm.y * shift)
    }

    /** Half widths left and right about [centre]; where not read, those of the nearest station that was. */
    fun halfWidths(): Pair<List<Double>, List<Double>> {
        val n = line.size
        val read = (0 until n).filter { known[it] }
        fun nearest(i: Int) = read.minBy { minOf(abs(it - i), n - abs(it - i)) }
        val half = (0 until n).map { i -> (if (known[i]) i else nearest(i)).let { (left[it] + right[it]) / 2 } }
        return half to half
    }
}

/** Reads the edges either side of [line] from [raster]. */
internal class EdgeReader(
    private val raster: VenueRaster,
    private val line: List<Xy>,
    private val options: TraceMapOptions,
) {
    private val n = line.size
    private val under = IntArray(n) { raster.at(line[it].x, line[it].y) ?: NoColour }
    private val shade = IntArray(n) { shadeAt(it) }

    /** The middle colour under the line near station [i], channel by channel. */
    private fun shadeAt(i: Int): Int {
        val reach = (options.shadeMeters / options.stationMeters).roundToInt()
        val near = (-reach..reach).map { under[(i + it + n) % n] }.filter { it != NoColour }
        if (near.isEmpty()) return NoColour
        fun middle(shift: Int) = near.map { (it shr shift) and Channel }.sorted()[near.size / 2]
        return (middle(RedShift) shl RedShift) or (middle(GreenShift) shl GreenShift) or middle(0)
    }

    private fun track(colour: Int?, like: Int): Boolean {
        if (colour == null || like == NoColour) return false
        fun near(shift: Int) =
            abs(((colour shr shift) and Channel) - ((like shr shift) and Channel)) <= options.colourTolerance
        return near(RedShift) && near(GreenShift) && near(0)
    }

    /** Metres from station [i] along ([dx], [dy]) to the track's edge; null when none is found within reach. */
    private fun edge(i: Int, dx: Double, dy: Double): Double? {
        val step = raster.metersPerPixel
        val run = max(1, (options.edgeRunMeters / step).roundToInt())
        var off = 0
        var k = 1
        while (k * step <= options.maxHalfWidthMeters + options.edgeRunMeters) {
            val on = track(raster.at(line[i].x + dx * k * step, line[i].y + dy * k * step), shade[i])
            off = if (on) 0 else off + 1
            if (off == run) return (k - run) * step
            k++
        }
        return null
    }

    fun read(): EdgeReading {
        val left = DoubleArray(n)
        val right = DoubleArray(n)
        val known = BooleanArray(n)
        val on = BooleanArray(n)
        for (i in 0 until n) {
            val a = line[(i - 1 + n) % n]
            val b = line[(i + 1) % n]
            val d = hypot(b.x - a.x, b.y - a.y).coerceAtLeast(MinChord)
            val nx = -(b.y - a.y) / d
            val ny = (b.x - a.x) / d
            on[i] = track(under[i].takeIf { it != NoColour }, shade[i])
            val l = if (on[i]) edge(i, nx, ny) else null
            val r = if (on[i]) edge(i, -nx, -ny) else null
            known[i] = l != null && r != null
            left[i] = l ?: 0.0
            right[i] = r ?: 0.0
        }
        return EdgeReading(line, middles(left, known), middles(right, known), known, on)
    }

    /** Each known value as the middle of itself and its known neighbours: a car parked on the edge moves nothing. */
    private fun middles(values: DoubleArray, known: BooleanArray): DoubleArray = DoubleArray(n) { i ->
        val near = (-MedianReach..MedianReach).map { (i + it + n) % n }.filter { known[it] }.map { values[it] }
        if (!known[i] || near.isEmpty()) values[i] else near.sorted()[near.size / 2]
    }
}

/** The uncertain stretches of stations [from]..[to] of [reading] as zones of corridor [corridorId], in its metres. */
private fun zones(
    reading: EdgeReading,
    corridorId: String,
    from: Int,
    to: Int,
    options: TraceMapOptions,
): List<UncertainZone> {
    val n = reading.line.size
    val found = mutableListOf<UncertainZone>()
    fun kind(i: Int): UncertainKind? = when {
        !reading.onTrack[i % n] -> UncertainKind.Unreadable
        !reading.known[i % n] -> UncertainKind.WidthUnknown
        else -> null
    }
    var start = from
    for (i in from..to) {
        val now = if (i < to) kind(i) else null
        val was = if (i > from) kind(i - 1) else null
        if (now != was || i == to) {
            val meters = (i - start) * options.stationMeters
            if (was != null && meters >= options.minZoneMeters) {
                found += UncertainZone(
                    corridorId, (start - from) * options.stationMeters, (i - from) * options.stationMeters, was,
                )
            }
            start = i
        }
    }
    return found
}

/** [points], a lap driven once round, as stations [spacing] apart; null when it is too short or does not close. */
internal fun evenLoop(points: List<Xy>, spacing: Double): List<Xy>? {
    if (points.size < MinTracePoints) return null
    return evenLap(points, spacing)
}

private fun evenLap(points: List<Xy>, spacing: Double): List<Xy>? {
    val gap = hypot(points.last().x - points.first().x, points.last().y - points.first().y)
    val closed = points + points.first()
    val along = DoubleArray(closed.size)
    for (i in 1 until closed.size) {
        along[i] = along[i - 1] + hypot(closed[i].x - closed[i - 1].x, closed[i].y - closed[i - 1].y)
    }
    val total = along.last()
    if (total < MinLoopMeters || gap > MaxClosingMeters) return null
    val count = (total / spacing).roundToInt()
    var piece = 0
    return (0 until count).map { k ->
        val at = total * k / count
        while (piece < closed.size - 2 && along[piece + 1] < at) piece++
        val length = along[piece + 1] - along[piece]
        val share = if (length > 0.0) ((at - along[piece]) / length).coerceIn(0.0, 1.0) else 0.0
        Xy(
            closed[piece].x + (closed[piece + 1].x - closed[piece].x) * share,
            closed[piece].y + (closed[piece + 1].y - closed[piece].y) * share,
        )
    }
}

/** A loop with each station the mean of itself and [reach] either side. */
internal fun smoothLoop(line: List<Xy>, reach: Int): List<Xy> {
    val n = line.size
    return line.indices.map { i ->
        var x = 0.0
        var y = 0.0
        for (k in -reach..reach) {
            x += line[(i + k + n) % n].x
            y += line[(i + k + n) % n].y
        }
        Xy(x / (2 * reach + 1), y / (2 * reach + 1))
    }
}

private fun Double.squared() = this * this

private const val NoColour = -1
private const val Channel = 0xFF
private const val RedShift = 16
private const val GreenShift = 8
private const val MinChord = 1e-6

/** Widths are the middle of seven stations': 14 m at 2 m stations. */
private const val MedianReach = 3

/** Under a fifth of a lap read is no map. */
private const val MinReadableShare = 0.2

private const val MinTracePoints = 50
private const val MinLoopMeters = 200.0

/** A lap's last fix is within this of its first: the end of the trace at the place it began. */
private const val MaxClosingMeters = 30.0
