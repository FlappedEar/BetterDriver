package com.flappedear.betterdriver.analysis.takeaways

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.corners.CornerPass
import com.flappedear.betterdriver.analysis.corners.cornerPasses
import com.flappedear.betterdriver.analysis.focus.FocusChange
import com.flappedear.betterdriver.analysis.focus.FocusMetric
import com.flappedear.betterdriver.analysis.focus.MaxCornerChanges
import com.flappedear.betterdriver.analysis.focus.NoChangeReason
import com.flappedear.betterdriver.analysis.focus.PassComparison
import com.flappedear.betterdriver.analysis.focus.PassProvenance
import com.flappedear.betterdriver.analysis.focus.PassValues
import com.flappedear.betterdriver.analysis.focus.comparePasses
import com.flappedear.betterdriver.analysis.focus.passProvenance
import com.flappedear.betterdriver.analysis.focus.passValues
import com.flappedear.betterdriver.analysis.segments.TrackSegmentType

// What to take away from one drive, corner by corner (FBBD-531, Arek: "w postmortem do analizy
// przydałoby się zrozumieć, co wynieść z tej jazdy"): where a corner went wrong, whether it came back
// on the later laps, which pass was the fastest and how it differed from the usual one, and the one
// thing to take to the next drive. Only from the session's own corners (the track's numbering, as the
// map shows it), so it holds on a real track with unnamed corners as on a sim track; what the coach
// said is laid over it by the coach (FBBD-531, coach module).

/** A pass this much slower than the corner's best, and at least this share of it, is an incident. */
const val IncidentLossSeconds = 1.0
const val IncidentLossShare = 0.15

/** A pass this much slower than the best, and at least this share of it, went wrong (a problem). */
const val ProblemLossSeconds = 0.3
const val ProblemLossShare = 0.04

/** Clean passes this much slower than the best on the median leave time worth a lesson. */
const val LessonLossSeconds = 0.1

/** Above this the lesson says what to change, not only that a problem did not come back. */
const val ChangeLossSeconds = 0.15

/**
 * The best pass's minimum speed this much above the usual one was how it was faster (km/h; mph
 * scaled). No longer used: the shared comparison's thresholds scale with the time (FBBD-540).
 */
const val SpeedDifferenceKmh = 2.0

/**
 * The best pass braking this many metres later or earlier than usual was how it was faster. No longer
 * used (FBBD-540).
 */
const val BrakingDifferenceMeters = 5.0

/** A corner's usual pass needs this many clean passes. */
const val MinimumCleanPasses = 2

/** At most this many lessons for the whole drive. */
const val MaximumLessons = 3

/**
 * At most this many of them about incidents: the summary lists every incident, and the lessons keep
 * room for the time lost on clean laps (Arek's own summary of 2026-12-02: one about stops, two about speed).
 */
const val MaximumIncidentLessons = 1

/**
 * One timed pass through a corner: [lossSeconds] slower than the corner's best pass of the drive,
 * [incident] when far slower (an off, a spin, a stop: [IncidentLossSeconds] and [IncidentLossShare], or
 * the car nearly stopped), [problem] when it went wrong at all ([ProblemLossSeconds], [ProblemLossShare]).
 * [entryTime] and [exitTime] are telemetry seconds, so cues said in the drive can be laid over it.
 */
data class TakeawayPass(
    val lapIndex: Int,
    val lapNumber: Int,
    val entryTime: Double?,
    val exitTime: Double?,
    val seconds: Double,
    val minimumSpeed: Double?,
    /** Metres before the corner entry the lap started to brake; more is earlier. */
    val brakingMeters: Double?,
    val brakingInferred: Boolean,
    val lossSeconds: Double,
    val incident: Boolean,
    val problem: Boolean,
)

/** The one thing to take from a corner to the next drive. */
enum class TakeawayLesson {
    /** Incidents on more than one lap: get through it without one first. */
    NoIncidents,

    /** The best pass carried more minimum speed than the usual one: carry [CornerTakeaway.best]'s. */
    CarrySpeed,

    /** The best pass braked later than usual. */
    BrakeLater,

    /** The best pass braked earlier than usual. */
    BrakeEarlier,

    /**
     * The best pass differed from the usual one in another way the comparison names (FBBD-540): its
     * [CornerTakeaway.changes] say what (speed in, brake release or pressure, coasting, throttle point,
     * exit speed).
     */
    Change,

    /** The corner went wrong once and not again, and a later pass was the best: keep that version. */
    OneOff,

    /**
     * Time between the usual and the best pass with no single measured difference: drive it as the
     * best. [CornerTakeaway.noChange] says why: the same driving (the line), or too few passes.
     */
    RepeatBest,

    /** Nothing to take away: the passes are close to the best. */
    Steady,
}

/**
 * One corner of the drive: its timed [passes] in lap order, the [best] one, the usual (median) clean
 * pass ([typicalSeconds], [typicalMinimumSpeed], [typicalBrakingMeters]) and the [lesson]. [changes]
 * are how the best pass differed from the usual clean ones ([comparePasses], FBBD-540: the same
 * comparison as the next-session focus and the live coach), at most [MaxCornerChanges] in driving
 * order; when none, [noChange] says why and [compared] what was alike.
 */
data class CornerTakeaway(
    val cornerId: String,
    val name: String,
    val speedUnit: String,
    val passes: List<TakeawayPass>,
    val best: TakeawayPass,
    val typicalSeconds: Double?,
    val typicalMinimumSpeed: Double?,
    val typicalBrakingMeters: Double?,
    val lesson: TakeawayLesson,
    val changes: List<FocusChange> = emptyList(),
    val noChange: NoChangeReason? = null,
    val compared: List<FocusMetric> = emptyList(),
) {
    val incidents: List<TakeawayPass> get() = passes.filter { it.incident }

    /** The usual clean pass against the best; null without [MinimumCleanPasses]. */
    val cleanLossSeconds: Double? get() = typicalSeconds?.let { it - best.seconds }

    private val baselineSeconds: Double get() = typicalSeconds ?: best.seconds

    /** Faster than usual despite an apparent stop. Check the telemetry before drawing conclusions. */
    val incidentsToReview: List<TakeawayPass> get() = incidents.filter { it.seconds < baselineSeconds }

    /** Suspect incidents cost no time and cannot cancel the time lost to another incident. */
    val incidentLossSeconds: Double
        get() = incidents.sumOf { (it.seconds - baselineSeconds).coerceAtLeast(0.0) }

    /** The first pass that went wrong; null when none did. */
    val firstProblem: TakeawayPass? get() = passes.firstOrNull { it.problem }

    /**
     * Whether the problem came back on a later lap: null without a problem or without a pass after it.
     */
    val recurred: Boolean?
        get() {
            val first = firstProblem ?: return null
            val later = passes.filter { it.lapIndex > first.lapIndex }
            return if (later.isEmpty()) null else later.any { it.problem }
        }

    /** How much more minimum speed the best pass carried than the usual one; null when not known. */
    val speedGain: Double? get() = typicalMinimumSpeed?.let { t -> best.minimumSpeed?.let { it - t } }

    /** How many metres later the best pass braked than the usual one; null when not comparable. */
    val brakingLater: Double? get() = typicalBrakingMeters?.let { t -> best.brakingMeters?.let { t - it } }

    /** Incidents on more than one lap: the corner's lesson is about them first. */
    val repeatedIncidents: Boolean get() = incidents.map { it.lapIndex }.distinct().size >= 2

    /**
     * How much this corner's lesson is worth, to rank the drive's lessons: the time the usual pass loses
     * to the best. A single incident counts for nothing here: once is not a habit, and the summary lists it.
     */
    val weightSeconds: Double
        get() = when (lesson) {
            TakeawayLesson.NoIncidents -> if (repeatedIncidents) incidentLossSeconds else 0.0
            TakeawayLesson.Steady -> 0.0
            else -> cleanLossSeconds ?: 0.0
        }
}

/**
 * The drive's corners in track order, and the [lessons] that matter most: incidents on more than one lap
 * first ([MaximumIncidentLessons]), then the most time.
 */
data class DriveTakeaways(val corners: List<CornerTakeaway>) {
    val lessons: List<CornerTakeaway>
        get() {
            val incidents = corners.filter { it.lesson == TakeawayLesson.NoIncidents && it.repeatedIncidents }
                .sortedByDescending { it.weightSeconds }.take(MaximumIncidentLessons)
            val rest = corners.filter {
                it.lesson != TakeawayLesson.Steady && it.lesson != TakeawayLesson.NoIncidents && it.weightSeconds > 0
            }
                .sortedByDescending { it.weightSeconds }
            return (incidents + rest).take(MaximumLessons)
        }

    /** Time all incidents cost. */
    val incidentLossSeconds: Double get() = corners.sumOf { it.incidentLossSeconds }

    /** The corner [cornerId]; null when the drive has none. */
    fun corner(cornerId: String): CornerTakeaway? = corners.firstOrNull { it.cornerId == cornerId }
}

/**
 * Each corner needs at least one clean timed pass. The reference is the fastest of those passes.
 * It can differ both from the raw theoretical best (which can include an incident) and from the
 * realistic optimal (which also considers transitions between corners).
 */
fun driveTakeaways(analysis: SessionAnalysis): DriveTakeaways? {
    val corners = analysis.segments?.segments.orEmpty().filter { it.type == TrackSegmentType.Corner }
    if (corners.isEmpty()) return null
    val provenance = analysis.passProvenance()
    val made = corners.mapNotNull { c ->
        val passes = cornerPasses(analysis, c.id)
        val values = passes.mapNotNull { p -> analysis.passValues(c.id, p.lapIndex)?.let { p.lapIndex to it } }.toMap()
        cornerTakeaway(c.id, c.name, passes, values, provenance)
    }
    return DriveTakeaways(made).takeIf { made.isNotEmpty() }
}

/**
 * Corner [cornerId] ([name]) from its [passes] in any order; null without a clean timed pass. [values] are
 * the passes as the comparison reads them, by lap index ([passValues]); without them only the
 * minimum speed and braking point of [passes] are compared.
 */
fun cornerTakeaway(
    cornerId: String,
    name: String,
    passes: List<CornerPass>,
    values: Map<Int, PassValues> = emptyMap(),
    provenance: PassProvenance = PassProvenance(),
): CornerTakeaway? {
    val grades = gradePasses(passes) ?: return null
    val best = grades.best
    val clean = grades.clean
    val typical = clean.takeIf { it.size >= MinimumCleanPasses }
    val braking = typical?.filter { it.brakingMeters != null && it.brakingInferred == best.brakingInferred }
        ?.takeIf { it.size >= MinimumCleanPasses && best.brakingMeters != null }
    val take = CornerTakeaway(
        cornerId = cornerId,
        name = name,
        speedUnit = grades.unit,
        passes = grades.passes,
        best = best,
        typicalSeconds = typical?.let { median(it.map(TakeawayPass::seconds)) },
        typicalMinimumSpeed = typical?.mapNotNull { it.minimumSpeed }
            ?.takeIf { it.size >= MinimumCleanPasses }?.let(::median),
        typicalBrakingMeters = braking?.let { median(it.map { p -> p.brakingMeters!! }) },
        lesson = TakeawayLesson.Steady,
    )
    val comparison = if (typical == null) {
        PassComparison.TooFew
    } else {
        fun valuesOf(p: TakeawayPass) = values[p.lapIndex]?.copy(seconds = p.seconds) ?: PassValues(
            seconds = p.seconds,
            // Metres before the entry, so more is earlier: along the lap, later is more.
            brakingPointMeters = p.brakingMeters?.let { -it },
            brakingProvenance = if (p.brakingInferred) "inferred" else "measured",
            minimumSpeed = p.minimumSpeed,
            speedUnit = grades.unit,
        )
        val others = typical.filter { it.lapIndex != best.lapIndex }.map(::valuesOf)
        comparePasses(
            listOf(valuesOf(best)), others, take.cleanLossSeconds, provenance,
            minimumFaster = 1, minimumOther = MinimumCleanPasses,
        )
    }
    val compared = take.copy(
        changes = comparison.changes,
        noChange = comparison.noChange,
        compared = comparison.compared,
    )
    return compared.copy(lesson = lessonOf(compared))
}

@Suppress("ReturnCount") // The lessons in order of what matters most.
private fun lessonOf(c: CornerTakeaway): TakeawayLesson {
    if (c.repeatedIncidents) return TakeawayLesson.NoIncidents
    val loss = c.cleanLossSeconds ?: 0.0
    if (loss >= ChangeLossSeconds) changeOf(c)?.let { return it }
    val first = c.firstProblem
    if (first != null && c.recurred == false && c.best.lapIndex > first.lapIndex) return TakeawayLesson.OneOff
    if (loss >= LessonLossSeconds) return changeOf(c) ?: TakeawayLesson.RepeatBest
    // One incident with nothing after it to show it did not come back: still worth saying.
    return if (first?.incident == true) TakeawayLesson.NoIncidents else TakeawayLesson.Steady
}

/**
 * What the best pass did differently from the usual one ([CornerTakeaway.changes]): more minimum
 * speed, another braking point, or another change; null for none.
 */
private fun changeOf(c: CornerTakeaway): TakeawayLesson? {
    val speed = c.changes.firstOrNull { it.metric == FocusMetric.MinimumSpeed }
    val braking = c.changes.firstOrNull { it.metric == FocusMetric.BrakingPoint }
    return when {
        speed != null && speed.delta > 0 -> TakeawayLesson.CarrySpeed
        braking != null -> if (braking.delta > 0) TakeawayLesson.BrakeLater else TakeawayLesson.BrakeEarlier
        c.changes.isNotEmpty() -> TakeawayLesson.Change
        else -> null
    }
}

internal fun median(values: List<Double>): Double {
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
}
