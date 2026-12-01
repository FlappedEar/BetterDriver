package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.live.GnssContinuity
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** The accuracy taken for a fix that reports none, metres: a 10 Hz or faster receiver under open sky. */
const val DefaultFixAccuracyMeters = 1.5

/** No fix is trusted better than this, whatever the receiver claims, metres. */
const val MinFixAccuracyMeters = 0.3

/** A fix worse than this is taken as this bad, so that it still tells the venue's far ends apart, metres. */
const val MaxFixAccuracyMeters = 25.0

/** How many hypotheses are kept at most: a few per junction in reach, with room for parallel strands. */
const val DefaultMaxHypotheses = 32

/**
 * Fixes within this many seconds count as one observation. A receiver's error drifts slowly, so ten
 * fixes in a second that all lie a metre beyond an edge are one piece of evidence, not ten.
 */
const val EvidenceSeconds = 1.0

/**
 * A hypothesis's cost fades with this time constant, seconds. Evidence older than a corner or two no
 * longer counts, so two strands closer together than the position error stay level for as long as
 * they run side by side and are only told apart where they part.
 */
const val MemorySeconds = 10.0

/**
 * A hypothesis is dropped when its cost is this far above the best one's. With [EvidenceSeconds] and
 * [HuberSigmas] that is three sigmas beyond the edge for a second and a half, or just over one sigma
 * for good; a strand the fixes cannot tell from the best one never gets there.
 */
const val PruneMargin = 12.0

/**
 * A new hypothesis starts this far behind the best one: half the margin, so it is kept, but it has to
 * fit the next fixes better than the one in place to take over. A car crossing another corridor on a
 * detour does not move there; a car that stays on it does within a second or two.
 */
const val SeedPenalty = 6.0

/**
 * New hypotheses are looked for when the last fix cost the best one this much: three sigmas wrong in
 * place or direction, so the car may be somewhere no hypothesis leads.
 */
const val SeedTriggerCost = 9.0

/**
 * After a gap in the fixes longer than this, microseconds, where the car was says nothing about where
 * it is: at speed it can be past several junctions. The place is then found from the fix alone.
 */
const val LongGapMicros = 5_000_000L

/**
 * Where two hypotheses fit the fixes equally well (a fork where both surfaces still overlap), the car
 * is shown on the one whose centre line it is nearer to. This is how much a whole second at the edge
 * counts for that, in units of cost: far less than any real evidence, and it prunes nothing.
 */
const val CentreWeight = 0.1

private const val MicrosPerSecond = 1e6

/**
 * How a [LayoutMatcher] is set up: how many hypotheses it keeps ([maxHypotheses]) and the accuracy it
 * takes for a fix that reports none ([defaultAccuracyMeters]).
 */
data class LayoutMatcherOptions(
    val maxHypotheses: Int = DefaultMaxHypotheses,
    val defaultAccuracyMeters: Double = DefaultFixAccuracyMeters,
) {
    init {
        require(maxHypotheses >= 1) { "the matcher needs a hypothesis" }
        require(defaultAccuracyMeters > 0.0) { "accuracy must be positive" }
    }
}

/**
 * Tells from the fixes which layout of a venue is driven, which way round, and where the car is on it
 * (FBBD-511). Feed it every fix in time order ([onFix]); a fix that is not later than the one before
 * is ignored. The same class runs live and over a recording: it uses no clock and no chance, so the
 * same fixes always give the same states.
 *
 * It keeps several hypotheses. Each is a walk through the graph with a place on its current edge and a
 * cost ([HypothesisStepper] says what a fix costs). At a node a hypothesis goes on along every edge
 * that leaves it, and the fixes that follow drop the wrong ones ([PruneMargin]). Two corridors closer
 * together than the position error both stay until they part.
 *
 * The layout is decided when every hypothesis left has driven the same cycle all the way round and is
 * back on it. It stays decided for as long as any hypothesis left still fits it, so a pit stop, a
 * detour, a gap in the fixes or a strand running alongside does not undo it; when none fits, the
 * layout is dropped, the epoch goes up and the next one is decided the same way.
 *
 * A gap in the fixes: after a short one the hypotheses are carried on, looked for as far ahead as the
 * car can have driven; after one longer than [LongGapMicros] the place is found again from the fix
 * alone. A detour: a hypothesis whose car leaves the corridor sideways is kept for up to
 * [MaxDetourMeters] and goes on giving the place along the corridor, so lap timing carries on; when the
 * car is back, the stretch is muted for line advice. Not thread safe.
 */
class LayoutMatcher(
    private val graph: VenueGraph,
    private val options: LayoutMatcherOptions = LayoutMatcherOptions(),
) {
    constructor(venue: VenuePackage, options: LayoutMatcherOptions = LayoutMatcherOptions()) :
        this(VenueGraph(venue), options)

    private val layouts = graph.layouts()
    private val book = WalkBook(graph)
    private val stepper = HypothesisStepper(graph, book)
    private val motion = FixMotion()
    private val continuity = GnssContinuity()
    private val mutes = MuteLog(graph)
    private val fitting = LongArray(book.words)
    private var hypotheses: List<Hypothesis> = emptyList()
    private var decided = -1
    private var epoch = 0
    private var last: LayoutState? = null

    /** Takes the next fix and says what is known with it. */
    fun onFix(fix: VenueFix): LayoutState {
        val before = last
        val usable = fix.lat.isFinite() && fix.lon.isFinite() && (before == null || fix.tMicros > before.tMicros)
        return if (usable) {
            val dtMicros = before?.let { fix.tMicros - it.tMicros }
            val lost = dtMicros != null && continuity.isGap(dtMicros)
            step(fix, dtMicros, lost)
            state(fix.tMicros, lost).also { last = it }
        } else {
            before ?: off(fix.tMicros, lost = false)
        }
    }

    private fun step(fix: VenueFix, dtMicros: Long?, lost: Boolean) {
        val accuracy = (fix.accuracyMeters?.takeIf { it.isFinite() } ?: options.defaultAccuracyMeters)
            .coerceIn(MinFixAccuracyMeters, MaxFixAccuracyMeters)
        val p = graph.frame.toXy(fix.lat, fix.lon)
        motion.update(p, fix, accuracy, dtMicros, lost)
        val seconds = if (dtMicros == null) EvidenceSeconds else dtMicros / MicrosPerSecond
        val reach = WindowSigmas * accuracy + WindowSlackMeters
        val context = FixContext(
            p = p,
            accuracy = accuracy,
            weight = min(seconds, EvidenceSeconds) / EvidenceSeconds,
            ahead = max(motion.stepMeters, motion.speedMps * seconds) * AheadStretch + reach,
            back = reach,
            motion = motion,
        )
        val next = ArrayList<Hypothesis>()
        if (dtMicros != null && dtMicros <= LongGapMicros) {
            val fade = exp(-seconds / MemorySeconds)
            for (h in hypotheses) {
                h.cost *= fade
                h.offCentre *= fade
                stepper.advance(h, context, next)
            }
        }
        val best = next.minByOrNull { it.cost }
        if (best == null) {
            stepper.seed(context, 0.0, next)
        } else if (best.lastCost >= SeedTriggerCost) {
            stepper.seed(context, best.cost + SeedPenalty, next)
        }
        hypotheses = pruned(next)
    }

    /** The best of [found], best first: within [PruneMargin] of the best, one per walk, no more than allowed. */
    private fun pruned(found: MutableList<Hypothesis>): List<Hypothesis> {
        found.sortBy { it.cost }
        val kept = ArrayList<Hypothesis>()
        for (h in found) {
            if (kept.size == options.maxHypotheses || h.cost > found[0].cost + PruneMargin) break
            if (kept.none { it.walk.sameAs(h.walk) }) kept.add(h)
        }
        return kept
    }

    private fun state(tMicros: Long, lost: Boolean): LayoutState {
        val changed = decided >= 0 && hypotheses.isNotEmpty() && hypotheses.none { it.walk.fits(decided) }
        if (changed) {
            decided = -1
            epoch++
        }
        if (decided < 0) decided = agreed()
        // On the decided layout the car is followed on a hypothesis that fits it, not on a strand beside it.
        val followed = hypotheses.filter { decided < 0 || it.walk.fits(decided) }
            .minByOrNull { it.cost + CentreWeight * it.offCentre }
        return if (followed == null) off(tMicros, lost) else on(tMicros, lost, changed, followed)
    }

    private fun on(tMicros: Long, lost: Boolean, changed: Boolean, followed: Hypothesis): LayoutState {
        mutes.follow(followed)
        fitting.fill(0L)
        hypotheses.forEach { it.walk.addFits(fitting) }
        val candidates = if (decided >= 0) 1 else fitting.sumOf { it.countOneBits() }
        val only = if (decided >= 0) decided else layouts.indices.firstOrNull { candidates == 1 && bit(it) } ?: -1
        return LayoutState(
            tMicros = tMicros,
            status = when {
                decided >= 0 -> LayoutStatus.Decided
                only >= 0 -> LayoutStatus.Likely
                else -> LayoutStatus.Undecided
            },
            layout = layouts.getOrNull(only),
            candidates = candidates,
            epoch = epoch,
            changed = changed,
            position = LayoutPosition(
                graph.edgeAt(followed.edge),
                followed.along,
                followed.lateral,
                followed.outside,
            ),
            lost = lost,
            detour = followed.offFixes >= DetourConfirmFixes,
            mutedZones = mutes.zones,
        )
    }

    private fun off(tMicros: Long, lost: Boolean) = LayoutState(
        tMicros = tMicros,
        status = LayoutStatus.Off,
        layout = layouts.getOrNull(decided),
        candidates = 0,
        epoch = epoch,
        changed = false,
        position = null,
        lost = lost,
        detour = false,
        mutedZones = mutes.zones,
    )

    /** The layout every hypothesis left has closed, -1 when there is none or they do not agree. */
    private fun agreed(): Int {
        val first = hypotheses.firstOrNull()?.walk?.closed ?: -1
        return if (hypotheses.all { it.walk.closed == first }) first else -1
    }

    private fun bit(layout: Int): Boolean =
        fitting[layout / Long.SIZE_BITS] and (1L shl (layout % Long.SIZE_BITS)) != 0L
}
