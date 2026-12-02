package com.flappedear.betterdriver.analysis.sim

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One complex of a lap (FBBD-513): corners close enough that the line through one sets the line
 * through the next, studied as one. [firstStation] is the lap's station where its [stretch]
 * starts; [span] is in the stretch's own stations. [corners] is how many bends it holds.
 */
class Complex(val index: Int, val firstStation: Int, val stretch: Corridor, val span: SearchSpan, val corners: Int) {
    /** The lap's station of the stretch's station [i]. */
    fun lapStation(i: Int, lapSize: Int): Int = (firstStation + i) % lapSize
}

/**
 * How a lap is cut into complexes. A bend is where the centre line turns tighter than
 * [cornerRadiusMeters]; bends less than [linkMeters] apart are one complex. The line may change
 * from [leadMeters] before the first bend to [tailMeters] after the last, never past half way to
 * the neighbouring complex, and is timed on to the tightest place of the next complex's first
 * bend, no further than [maxHorizonMeters] after the gate. [smoothMeters]: the centre line's
 * turning is averaged over this before bends are read.
 */
class ComplexOptions(
    val cornerRadiusMeters: Double = 200.0,
    val linkMeters: Double = 80.0,
    val leadMeters: Double = 100.0,
    val tailMeters: Double = 120.0,
    val maxHorizonMeters: Double = 400.0,
    val smoothMeters: Double = 20.0,
)

/**
 * The complexes of [lap], a closed corridor, in driving order from its first station. Empty for a
 * lap with no bend tighter than [ComplexOptions.cornerRadiusMeters] or with nothing but bends.
 */
fun findComplexes(lap: Corridor, options: ComplexOptions = ComplexOptions()): List<Complex> {
    require(lap.centre.closed) { "complexes are found on a lap" }
    val n = lap.size
    val meters = lap.centre.length / n
    fun stations(m: Double) = max(1, (m / meters).roundToInt())
    val window = stations(options.smoothMeters / 2)
    val turning = DoubleArray(n) { i ->
        (-window..window).sumOf { abs(lap.centre.curvature[(i + it + n) % n]) } / (2 * window + 1)
    }
    val bent = BooleanArray(n) { turning[it] > 1 / options.cornerRadiusMeters }
    val bends = bends(bent)
    val groups = linked(bends, n, stations(options.linkMeters))
    if (groups.size < 2) return single(lap, groups, options, ::stations)
    return groups.mapIndexed { g, group ->
        val before = groups[(g - 1 + groups.size) % groups.size]
        val after = groups[(g + 1) % groups.size]
        val gapBefore = (group.first().first - before.last().last + n) % n
        val gapAfter = (after.first().first - group.last().last + n) % n
        val from = group.first().first - min(stations(options.leadMeters), gapBefore / 2)
        val gate = group.last().last + min(stations(options.tailMeters), gapAfter / 2)
        // The tightest place of the next complex's first bend, counted on from this one's last.
        val next = after.first()
        // A group that lies over the start counts its first bends from before it: below zero.
        fun turningAt(i: Int) = turning[((i % n) + n) % n]
        val tightest = next.maxOf(::turningAt)
        val tight = next.filter { turningAt(it) >= tightest * TightShare }
        val apex = tight[tight.size / 2]
        val ahead = (apex - group.last().last + n) % n
        val horizon = max(gate, min(group.last().last + ahead, gate + stations(options.maxHorizonMeters)))
        complex(lap, from, gate, horizon, group.size)
    }.sortedBy { it.firstStation }.mapIndexed { i, c -> Complex(i, c.firstStation, c.stretch, c.span, c.corners) }
}

/** The runs of bent stations round the lap as first..last; a run over the start ends past the lap's end. */
private fun bends(bent: BooleanArray): List<IntRange> {
    val n = bent.size
    val start = bent.indexOfFirst { !it }
    if (start < 0 || bent.none { it }) return emptyList()
    val runs = mutableListOf<IntRange>()
    var first = -1
    for (step in 1..n) {
        val i = start + step
        if (bent[i % n] && first < 0) first = i
        if (!bent[i % n] && first >= 0) {
            runs += first until i
            first = -1
        }
    }
    return runs
}

/** [bends] joined where fewer than [link] stations lie between one and the next. */
private fun linked(bends: List<IntRange>, n: Int, link: Int): List<List<IntRange>> {
    if (bends.isEmpty()) return emptyList()
    val groups = mutableListOf(mutableListOf(bends.first()))
    for (bend in bends.drop(1)) {
        if (bend.first - groups.last().last().last < link) groups.last() += bend else groups += mutableListOf(bend)
    }
    // Round the lap: the last group joins the first when they are that close over the start.
    val over = groups.first().first().first + n - groups.last().last().last
    if (groups.size > 1 && over < link) {
        val last = groups.removeAt(groups.size - 1)
        groups[0] = (last.map { it.first - n..it.last - n } + groups[0]).toMutableList()
    }
    return groups
}

/** A lap that is one complex: timed to its own gate, with what straight it has shared before and after. */
private fun single(
    lap: Corridor,
    groups: List<List<IntRange>>,
    options: ComplexOptions,
    stations: (Double) -> Int,
): List<Complex> {
    val group = groups.singleOrNull().orEmpty()
    val free = if (group.isEmpty()) 0 else lap.size - (group.last().last - group.first().first + 1)
    if (free < MinFreeStations) return emptyList()
    val from = group.first().first - min(stations(options.leadMeters), free / 2)
    val gate = group.last().last + min(stations(options.tailMeters), free / 2 - 2)
    return listOf(complex(lap, from, gate, gate, group.size))
}

private fun complex(lap: Corridor, from: Int, gate: Int, horizon: Int, corners: Int): Complex {
    val n = lap.size
    // Two stations past the horizon, so the turning there is read from both sides.
    val count = min(n, horizon - from + 1 + EndStations)
    val first = ((from % n) + n) % n
    val last = min(horizon - from, count - 1)
    return Complex(0, first, lap.stretch(first, count), SearchSpan(0, min(gate - from, last), last), corners)
}

/**
 * The corridor through the points ([x], [y]) with edges [left] and [right] at each, read again at
 * stations [spacingMeters] apart along it (as near as a whole number of them fits). A map's stations
 * fall where its drawing put them; a search wants them even.
 */
@Suppress("LongParameterList") // A corridor's four columns, and how to read them.
fun evenCorridor(
    x: DoubleArray,
    y: DoubleArray,
    left: DoubleArray,
    right: DoubleArray,
    closed: Boolean,
    spacingMeters: Double = DefaultStationMeters,
): Corridor {
    val m = x.size
    require(m >= 2 && y.size == m && left.size == m && right.size == m) { "one of each per point" }
    val pieces = if (closed) m else m - 1
    val along = DoubleArray(pieces + 1)
    for (i in 0 until pieces) along[i + 1] = along[i] + hypot(x[(i + 1) % m] - x[i], y[(i + 1) % m] - y[i])
    val total = along[pieces]
    val steps = max(SimPath.MinStations, (total / spacingMeters).roundToInt())
    val n = if (closed) steps else steps + 1
    var piece = 0
    fun read(of: DoubleArray, at: Double): Double {
        while (piece < pieces - 1 && along[piece + 1] < at) piece++
        val length = along[piece + 1] - along[piece]
        val share = if (length > 0.0) (at - along[piece]) / length else 0.0
        return of[piece] + (of[(piece + 1) % m] - of[piece]) * share.coerceIn(0.0, 1.0)
    }
    val xs = DoubleArray(n)
    val ys = DoubleArray(n)
    val ls = DoubleArray(n)
    val rs = DoubleArray(n)
    for (i in 0 until n) {
        val at = total * i / steps
        xs[i] = read(x, at)
        ys[i] = read(y, at)
        ls[i] = read(left, at)
        rs[i] = read(right, at)
    }
    return Corridor(SimPath(xs, ys, closed), ls, rs)
}

/** Stations two metres apart: a tenth of a second at 70 km/h, and several to a car's length. */
const val DefaultStationMeters = 2.0

/** A lap needs this many stations that are not bend for a complex to have a way in and a way out. */
private const val MinFreeStations = 20

/** A bend is at its tightest wherever it turns within a twentieth of its most; the middle of that is its apex. */
private const val TightShare = 0.95

/** Stations kept past a horizon. */
private const val EndStations = 2
