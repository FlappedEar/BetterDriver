package com.flappedear.betterdriver.analysis.line

import com.flappedear.betterdriver.timing.gear.FullPedalPct
import kotlin.math.abs

// Why the exit was slow (FBBD-518): Arek, 1 Dec 2026, "speed on the straight is the result of the
// corner exit and the gear; the throttle on the exit is a result too; after the session it should
// be shown clearly". One corner of the line plan, your lap against your target pass, read as a chain
// in driving order: braking, the slowest point, the wheel opening, back on the throttle, the speed
// at the corner's end, the gear, the speed at the end of the straight. The chain names the first
// link where the lap falls behind and the links that follow from it, never a cause the data does
// not show: a link without its channel (no steering, no engine speed) is left out.

/** One link of the chain, in driving order. */
enum class ChainLink { Brake, Apex, Wheel, Throttle, Gear, Exit, Straight }

/**
 * What a link is in the chain: where the loss starts ([Origin]), a link that is worse after it
 * ([Follows]), or one where your lap does what the target does, or better ([Same]).
 */
enum class ChainRole { Origin, Follows, Same }

/**
 * One link: your lap minus the target. [meters] for a place, positive later (the braking point, the
 * slowest point, the wheel opening, back on the throttle); [kmh] for a speed, positive faster;
 * [gear] and [targetGear] for the gear at the slowest point.
 */
data class ChainStep(
    val link: ChainLink,
    val role: ChainRole,
    val meters: Double? = null,
    val kmh: Double? = null,
    val gear: Int? = null,
    val targetGear: Int? = null,
    /** Where the throttle is first full after the slowest point, your lap minus the target; positive later. */
    val fullThrottleMeters: Double? = null,
)

/** Time lost over one stretch of the corner's window, your lap minus the target, positive lost. */
data class ChainStretch(val name: ChainStretchName, val seconds: Double)

/** Braking up to the target's slowest point, from there to the corner's end, and the straight after it. */
enum class ChainStretchName { Entry, Exit, Straight }

/**
 * The chain of one corner. [origin] is where the loss starts; null when your lap is not behind the
 * target anywhere it can name. [fallsBehindMeters] is how far before the corner's end your speed
 * falls below the target's and stays below up to it (null when the exit is not slower);
 * [fromThereSeconds] is the time lost from that point to the end of the window.
 */
data class ExitChain(
    val name: String,
    val gainSeconds: Double,
    val steps: List<ChainStep>,
    val origin: ChainLink?,
    val stretches: List<ChainStretch>,
    val fallsBehindMeters: Double? = null,
    val fromThereSeconds: Double? = null,
    /** Whether the exit itself was slower than the target's, whatever its role in the chain. */
    val slowExit: Boolean = false,
    /** Both speeds through the window, for the chart (UI-332 B); empty where not read. */
    val speeds: ChainSpeeds = ChainSpeeds(),
) {

    fun step(link: ChainLink): ChainStep? = steps.firstOrNull { it.link == link }
}

/** One speed reading: [meters] from the start of the window's shared stretch, [kmh] there. */
data class ChainSpeed(val meters: Double, val kmh: Double)

/**
 * Your speed and the target's through the window (UI-332 B), on one distance scale from where both
 * passes have points, with where the target brakes, is slowest and is back on the throttle, the
 * corner's end, and where your speed falls behind for good; each null where not known.
 */
data class ChainSpeeds(
    val yours: List<ChainSpeed> = emptyList(),
    val target: List<ChainSpeed> = emptyList(),
    val brakeMeters: Double? = null,
    val apexMeters: Double? = null,
    val throttleMeters: Double? = null,
    val cornerEndMeters: Double? = null,
    val behindMeters: Double? = null,
) {
    /** The longer of the two, at least 1 m. */
    val meters: Double get() = (yours + target).maxOfOrNull { it.meters }?.coerceAtLeast(1.0) ?: 1.0
}

/**
 * Differences smaller than these are not a link: [placeMeters] and [speedKmh] as for the line's
 * advice ([LineThresholds]).
 */
data class ChainThresholds(
    val placeMeters: Double = LineThresholds().placeMeters,
    val speedKmh: Double = LineThresholds().speedKmh,
    /** Without the corner's end in the plan, it is taken this far after the target's slowest point. */
    val exitAfterApexMeters: Double = ExitMeters,
    /** A window that ends this soon after the corner has no straight of its own (the next corner follows). */
    val minStraightMeters: Double = 20.0,
)

/**
 * The chain of [corner] (FBBD-518): its reference lap against its target, null where there is no
 * time to find or the passes cannot be read along the window.
 */
@Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod")
fun exitChain(corner: PlanCorner, thresholds: ChainThresholds = ChainThresholds()): ExitChain? {
    if (corner.gainSeconds <= 0.0) return null
    // Both passes measured from the window's start, so a pass missing its first points still lines up.
    val yours = Along.of(corner.reference, corner.startMeters) ?: return null
    val target = Along.of(corner.target, corner.startMeters) ?: return null
    val from = maxOf(yours.first, target.first)
    val end = minOf(yours.length, target.length)
    if (end <= from) return null

    val apexAt = target.at(corner.target.apex) ?: yours.at(corner.reference.apex) ?: return null
    val cornerEnd = corner.cornerEndMeters?.let { target.atProgress(it) }
        ?.takeIf { it > apexAt } ?: (apexAt + thresholds.exitAfterApexMeters).coerceAtMost(end)

    // The steps, your lap minus the target.
    fun place(a: Double?, b: Double?) = if (a != null && b != null) a - b else null
    val brake = place(yours.at(corner.reference.brake), target.at(corner.target.brake))
    val apexPlace = place(yours.at(corner.reference.apex), target.at(corner.target.apex))
    val apexKmh = place(corner.reference.apex?.speedKmh, corner.target.apex?.speedKmh)
    val wheel = place(
        corner.reference.steering?.unwindAt?.minus(corner.startMeters),
        corner.target.steering?.unwindAt?.minus(corner.startMeters),
    )
    val throttle = place(yours.at(corner.reference.throttle), target.at(corner.target.throttle))
    val exitKmh = place(yours.speedAt(cornerEnd), target.speedAt(cornerEnd))
    val straightKmh = place(yours.speedAt(end), target.speedAt(end))
    val gear = corner.reference.apexGear
    val targetGear = corner.target.apexGear

    // Full throttle: the first point after the slowest one at [FullPedalPct] or more.
    val full = place(yours.fullThrottleAfter(yours.at(corner.reference.apex)), target.fullThrottleAfter(apexAt))
    val straight = end - cornerEnd >= thresholds.minStraightMeters

    fun later(m: Double?) = m != null && m >= thresholds.placeMeters
    fun earlier(m: Double?) = m != null && m <= -thresholds.placeMeters
    fun slower(k: Double?) = k != null && k <= -thresholds.speedKmh
    fun faster(k: Double?) = k != null && k >= thresholds.speedKmh
    val throttleLater = later(throttle) || later(full)
    val higherGear = gear != null && targetGear != null && gear > targetGear

    // Where the speed falls behind for good: back from the corner's end while your lap is slower.
    val behindFrom = if (slower(exitKmh)) {
        var x = cornerEnd
        while (x - Step >= from && slower(place(yours.speedAt(x - Step), target.speedAt(x - Step)))) x -= Step
        x
    } else {
        null
    }

    val losses = mutableSetOf<ChainLink>()
    if (earlier(brake)) losses += ChainLink.Brake
    if (slower(apexKmh)) losses += ChainLink.Apex
    if (later(wheel)) losses += ChainLink.Wheel
    if (throttleLater) losses += ChainLink.Throttle
    if (slower(exitKmh)) losses += ChainLink.Exit
    if (higherGear) losses += ChainLink.Gear
    if (straight && slower(straightKmh)) losses += ChainLink.Straight

    val origin: ChainLink? = when {
        // Behind already before the target's slowest point: the braking or the entry.
        behindFrom != null && behindFrom < apexAt - thresholds.placeMeters ->
            if (earlier(brake)) ChainLink.Brake else ChainLink.Apex.also { losses += it }
        // Behind after it: the exit. What came before the throttle, first.
        behindFrom != null -> when {
            slower(apexKmh) -> ChainLink.Apex
            // In faster, so the car was still turning when the target was back on the throttle.
            faster(apexKmh) && (throttleLater || later(wheel)) -> ChainLink.Apex.also { losses += it }
            // Turned in early: the slowest point comes before the target's and the exit is tighter.
            earlier(apexPlace) && (throttleLater || later(wheel)) -> ChainLink.Apex.also { losses += it }
            later(wheel) -> ChainLink.Wheel
            throttleLater -> ChainLink.Throttle
            higherGear -> ChainLink.Gear
            // Back on the throttle no later, still slower: less throttle, or the car would not take it.
            else -> ChainLink.Exit
        }
        // The exit is not slower: the first link that is.
        else -> ChainLink.entries.firstOrNull { it in losses }
    }

    val shown = buildList {
        add(ChainStep(ChainLink.Brake, ChainRole.Same, meters = brake))
        add(ChainStep(ChainLink.Apex, ChainRole.Same, meters = apexPlace, kmh = apexKmh))
        if (wheel != null) add(ChainStep(ChainLink.Wheel, ChainRole.Same, meters = wheel))
        add(ChainStep(ChainLink.Throttle, ChainRole.Same, meters = throttle, fullThrottleMeters = full))
        // The gear is the one at the slowest point: it comes before the exit it pulls out of.
        if (gear != null && targetGear != null) {
            add(ChainStep(ChainLink.Gear, ChainRole.Same, gear = gear, targetGear = targetGear))
        }
        add(ChainStep(ChainLink.Exit, ChainRole.Same, kmh = exitKmh))
        if (straight) add(ChainStep(ChainLink.Straight, ChainRole.Same, kmh = straightKmh))
    }
    val originIndex = shown.indexOfFirst { it.link == origin }
    val steps = shown.mapIndexed { i, s ->
        val role = when {
            i == originIndex -> ChainRole.Origin
            originIndex in 0 until i && s.link in losses -> ChainRole.Follows
            else -> ChainRole.Same
        }
        s.copy(role = role)
    }

    // Time lost along the window, scaled to the corner's time to find where the two roughly agree.
    val lost = { x: Double -> (yours.timeAt(x) - yours.timeAt(from)) - (target.timeAt(x) - target.timeAt(from)) }
    val raw = listOfNotNull(
        ChainStretchName.Entry to lost(apexAt),
        // Without a straight of its own the window's last metres count with the exit.
        ChainStretchName.Exit to lost(if (straight) cornerEnd else end) - lost(apexAt),
        (ChainStretchName.Straight to lost(end) - lost(cornerEnd)).takeIf { straight },
    )
    val total = lost(end)
    val scale = if (total > 0.0 && corner.gainSeconds / total in MinScale..MaxScale) corner.gainSeconds / total else 1.0
    return ExitChain(
        name = corner.name,
        gainSeconds = corner.gainSeconds,
        steps = steps,
        origin = origin,
        stretches = raw.map { (n, s) -> ChainStretch(n, s * scale) },
        fallsBehindMeters = behindFrom?.let { cornerEnd - it },
        fromThereSeconds = behindFrom?.let { (lost(end) - lost(it)) * scale },
        slowExit = slower(exitKmh),
        speeds = ChainSpeeds(
            yours = yours.speeds(from, end),
            target = target.speeds(from, end),
            brakeMeters = target.at(corner.target.brake)?.minus(from)?.takeIf { it >= 0.0 },
            apexMeters = apexAt - from,
            throttleMeters = target.at(corner.target.throttle)?.minus(from)?.takeIf { it >= 0.0 },
            cornerEndMeters = cornerEnd - from,
            behindMeters = behindFrom?.minus(from),
        ),
    )
}

/**
 * The chain of [corner]'s typical pass (FBBD-518, UI-333 A: what you lose on every lap) against the
 * pass driven twice the coach aims at; null without a typical pass in the plan, or when it is within
 * [LineThresholds.gainSeconds] of the target.
 */
fun typicalChain(corner: PlanCorner, thresholds: ChainThresholds = ChainThresholds()): ExitChain? {
    val typical = corner.typical ?: return null
    val target = corner.drivenTarget
    val gain = typical.seconds - target.seconds
    return exitChain(corner.copy(reference = typical, target = target, gainSeconds = gain), thresholds)
        .takeIf { gain >= LineThresholds().gainSeconds }
}

/** The chain of every corner of [plan] with time to find, most time first. */
fun exitChains(plan: LinePlan, thresholds: ChainThresholds = ChainThresholds()): List<ExitChain> =
    plan.ranked.mapNotNull { exitChain(it, thresholds) }

/** Distance along the window of one pass: from its first point, unwrapped over the start/finish line. */
private class Along(private val points: List<PlanPoint>, private val along: DoubleArray) {
    val first: Double get() = along.first()
    val length: Double get() = along.last()

    /** The distance of the point nearest [progress] (a place on the axis). */
    fun atProgress(progress: Double): Double? {
        val i = points.indices.minByOrNull { abs(points[it].progressMeters - progress) } ?: return null
        // Between stations: the mark's own place, up to a station either side.
        val off = (progress - points[i].progressMeters).coerceIn(-LineStepMeters, LineStepMeters)
        return (along[i] + off).coerceIn(0.0, length)
    }

    fun at(mark: PlanMark?): Double? = mark?.let { atProgress(it.progressMeters) }

    // Every point has a speed: [of] keeps only those.
    fun speedAt(x: Double): Double = between(x) { it.speedKmh!! }

    /** [value] at [x], between the points either side of it. */
    private fun between(x: Double, value: (PlanPoint) -> Double): Double {
        val i = index(x)
        val a = value(points[i])
        if (i + 1 >= points.size) return a
        val span = along[i + 1] - along[i]
        val f = if (span > 0.0) ((x - along[i]) / span).coerceIn(0.0, 1.0) else 0.0
        return a + (value(points[i + 1]) - a) * f
    }

    /**
     * Seconds from the first point to [x]: from the times the lap was at each point where the plan
     * has them (as the lap was timed), else from the speed at each point.
     */
    fun timeAt(x: Double): Double {
        if (timed) return between(x) { it.seconds!! }
        var t = 0.0
        for (i in 1 until points.size) {
            if (along[i - 1] >= x) break
            val ds = minOf(along[i], x) - along[i - 1]
            val v = listOfNotNull(points[i - 1].speedKmh, points[i].speedKmh).average() / KmhPerMps
            if (v > MinSpeedMps) t += ds / v
        }
        return t
    }

    private val timed = points.all { it.seconds != null }

    /** The speed at every point from [from] to [to], measured from [from]. */
    fun speeds(from: Double, to: Double): List<ChainSpeed> = points.indices
        .filter { along[it] in from..to }
        .map { ChainSpeed(along[it] - from, points[it].speedKmh!!) }

    /** The first point from [from] on with the throttle at [FullPedalPct] or more; null without the throttle. */
    fun fullThrottleAfter(from: Double?): Double? {
        if (from == null) return null
        val i = points.indices.firstOrNull { along[it] >= from && (points[it].throttlePct ?: -1.0) >= FullPedalPct }
        return i?.let { along[it] }
    }

    private fun index(x: Double): Int {
        var i = 0
        while (i + 1 < points.size && along[i + 1] <= x) i++
        return i
    }

    companion object {
        /** [pass] measured from [windowStart], the progress where its window starts. */
        fun of(pass: PlanPass, windowStart: Double): Along? {
            val read = pass.line.filter { it.speedKmh != null }
            // A pass that ends where its lap ends, over the start/finish line, reads its last points
            // from the lap's start: its time runs back there. Those points are not this pass.
            val back = read.zipWithNext().indexOfFirst { (a, b) ->
                a.seconds != null && b.seconds != null && b.seconds < a.seconds
            }
            val points = if (back >= 0) read.take(back + 1) else read
            if (points.size < 2) return null
            val along = DoubleArray(points.size)
            // Its first point may come after the window's start where the lap had no fix there; a
            // first point "before" the start is over the start/finish line of a window that crosses it.
            along[0] = (points[0].progressMeters - windowStart).takeIf { it in 0.0..MaxLeadMeters } ?: 0.0
            for (i in 1 until points.size) {
                val step = points[i].progressMeters - points[i - 1].progressMeters
                // Over the start/finish line the progress starts again from 0: one station on.
                along[i] = along[i - 1] + if (step < 0) LineStepMeters else step
            }
            return Along(points, along)
        }
    }
}

private const val Step = LineStepMeters
private const val KmhPerMps = 3.6
private const val MinSpeedMps = 1.0
private const val MinScale = 0.5
private const val MaxScale = 2.0

/** A pass that starts further than this into its window is not read from the window's start. */
private const val MaxLeadMeters = 200.0
