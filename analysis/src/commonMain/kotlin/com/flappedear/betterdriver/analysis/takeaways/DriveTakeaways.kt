package com.flappedear.betterdriver.analysis.takeaways

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.corners.CornerPass
import com.flappedear.betterdriver.analysis.corners.cornerPasses
import com.flappedear.betterdriver.analysis.data.normalizedSpeedUnit
import com.flappedear.betterdriver.analysis.segments.TrackSegmentType
import kotlin.math.max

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

/** The best pass's minimum speed this much above the usual one is how it was faster (km/h; mph scaled). */
const val SpeedDifferenceKmh = 2.0

/** The best pass braking this many metres later or earlier than usual is how it was faster. */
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

private const val StoppedKmh = 15.0
private const val KmhPerMph = 1.609344
private const val KmhPerMetrePerSecond = 3.6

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

    /** The corner went wrong once and not again, and a later pass was the best: keep that version. */
    OneOff,

    /** Time between the usual and the best pass with no single measured difference: drive it as the best. */
    RepeatBest,

    /** Nothing to take away: the passes are close to the best. */
    Steady,
}

/**
 * One corner of the drive: its timed [passes] in lap order, the [best] one, the usual (median) clean
 * pass ([typicalSeconds], [typicalMinimumSpeed], [typicalBrakingMeters]) and the [lesson].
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
) {
    val incidents: List<TakeawayPass> get() = passes.filter { it.incident }

    /** The usual clean pass against the best; null without [MinimumCleanPasses]. */
    val cleanLossSeconds: Double? get() = typicalSeconds?.let { it - best.seconds }

    /** Time the incidents cost against the usual pass (else the best). */
    val incidentLossSeconds: Double
        get() = incidents.sumOf { it.seconds - (typicalSeconds ?: best.seconds) }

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
 * The takeaways of [analysis]: every corner of its segments with a timed pass. Null without corners
 * (no track, or no lap to time them on).
 */
fun driveTakeaways(analysis: SessionAnalysis): DriveTakeaways? {
    val corners = analysis.segments?.segments.orEmpty().filter { it.type == TrackSegmentType.Corner }
    if (corners.isEmpty()) return null
    val made = corners.mapNotNull { c -> cornerTakeaway(c.id, c.name, cornerPasses(analysis, c.id)) }
    return DriveTakeaways(made).takeIf { made.isNotEmpty() }
}

/** Corner [cornerId] ([name]) from its [passes] in any order; null without a timed pass. */
fun cornerTakeaway(cornerId: String, name: String, passes: List<CornerPass>): CornerTakeaway? {
    val timed = passes.filter { it.seconds != null }.sortedBy { it.lapIndex }
    val bestSeconds = timed.minOfOrNull { it.seconds!! } ?: return null
    val unit = timed.firstOrNull { it.speedUnit.isNotBlank() }?.speedUnit.orEmpty()
    val kmh = kmhPer(unit)
    val graded = timed.map { p ->
        val s = p.seconds!!
        val loss = s - bestSeconds
        val stopped = kmh != null && p.minimumSpeed != null && p.minimumSpeed * kmh < StoppedKmh
        val incident = stopped || loss >= max(IncidentLossSeconds, IncidentLossShare * bestSeconds)
        TakeawayPass(
            lapIndex = p.lapIndex,
            lapNumber = p.lapNumber,
            entryTime = p.entryTime,
            exitTime = p.exitTime,
            seconds = s,
            minimumSpeed = p.minimumSpeed,
            brakingMeters = p.brakingBeforeEntryMeters,
            brakingInferred = p.brakingInferred,
            lossSeconds = loss,
            incident = incident,
            problem = incident || loss >= max(ProblemLossSeconds, ProblemLossShare * bestSeconds),
        )
    }
    // The earliest of equally fast passes is the best: the one the driver found first.
    val best = graded.first { it.seconds == bestSeconds }
    val clean = graded.filter { !it.incident }
    val typical = clean.takeIf { it.size >= MinimumCleanPasses }
    val braking = typical?.filter { it.brakingMeters != null && it.brakingInferred == best.brakingInferred }
        ?.takeIf { it.size >= MinimumCleanPasses && best.brakingMeters != null }
    val take = CornerTakeaway(
        cornerId = cornerId,
        name = name,
        speedUnit = unit,
        passes = graded,
        best = best,
        typicalSeconds = typical?.let { median(it.map(TakeawayPass::seconds)) },
        typicalMinimumSpeed = typical?.mapNotNull { it.minimumSpeed }
            ?.takeIf { it.size >= MinimumCleanPasses }?.let(::median),
        typicalBrakingMeters = braking?.let { median(it.map { p -> p.brakingMeters!! }) },
        lesson = TakeawayLesson.Steady,
    )
    return take.copy(lesson = lessonOf(take, kmh))
}

@Suppress("ReturnCount") // The lessons in order of what matters most.
private fun lessonOf(c: CornerTakeaway, kmh: Double?): TakeawayLesson {
    if (c.repeatedIncidents) return TakeawayLesson.NoIncidents
    val loss = c.cleanLossSeconds ?: 0.0
    if (loss >= ChangeLossSeconds) changeOf(c, kmh)?.let { return it }
    val first = c.firstProblem
    if (first != null && c.recurred == false && c.best.lapIndex > first.lapIndex) return TakeawayLesson.OneOff
    if (loss >= LessonLossSeconds) return TakeawayLesson.RepeatBest
    // One incident with nothing after it to show it did not come back: still worth saying.
    return if (first?.incident == true) TakeawayLesson.NoIncidents else TakeawayLesson.Steady
}

/** What the best pass did differently from the usual one: more speed, or another braking point; null for neither. */
private fun changeOf(c: CornerTakeaway, kmh: Double?): TakeawayLesson? {
    val speed = c.speedGain
    val later = c.brakingLater
    return when {
        speed != null && kmh != null && speed * kmh >= SpeedDifferenceKmh -> TakeawayLesson.CarrySpeed
        later != null && later >= BrakingDifferenceMeters -> TakeawayLesson.BrakeLater
        later != null && later <= -BrakingDifferenceMeters -> TakeawayLesson.BrakeEarlier
        else -> null
    }
}

/** Km/h per one [unit] of speed; null for a unit not known. */
private fun kmhPer(unit: String): Double? = when (normalizedSpeedUnit(unit)) {
    "km/h" -> 1.0
    "mph" -> KmhPerMph
    else -> if (unit.trim().lowercase() == "m/s") KmhPerMetrePerSecond else null
}

private fun median(values: List<Double>): Double {
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
}
