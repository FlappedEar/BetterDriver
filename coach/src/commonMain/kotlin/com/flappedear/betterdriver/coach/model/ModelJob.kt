package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.analysis.sim.CarLimits
import com.flappedear.betterdriver.analysis.sim.Complex
import com.flappedear.betterdriver.analysis.sim.ComplexStudy
import com.flappedear.betterdriver.analysis.sim.CorridorPass
import com.flappedear.betterdriver.analysis.sim.DrivenSamples
import com.flappedear.betterdriver.analysis.sim.LineSearchOptions
import com.flappedear.betterdriver.analysis.sim.StudyOptions
import com.flappedear.betterdriver.analysis.sim.corridorPasses
import com.flappedear.betterdriver.analysis.sim.studyComplex
import kotlin.math.abs
import kotlin.math.max

/**
 * The car as the model drives it (FBBD-512): its [limits], a [version] that changes whenever they
 * do, and whether they are [known] well enough to plan with. A calm first lap shows the layout,
 * not the grip: until harder laps have, [known] is false and nothing is advised.
 */
class CarModel(val limits: CarLimits, val version: String, val known: Boolean)

/** Works the car model out of what was driven; null when there is nothing to work it out from. */
fun interface CarModelSource {
    fun from(samples: DrivenSamples): CarModel?
}

/**
 * The study a lap's sums can afford between two laps on a phone (FBBD-517): changes tried every
 * 20 m, in three lengths, and the fastest line looked for in eight rounds. On Arek's Silesia Ring
 * laps the search as the analysis runs it took minutes a lap, longer than the lap.
 */
val LiveStudy = StudyOptions(
    search = LineSearchOptions(
        spacingMeters = 20.0,
        halfWidthsMeters = listOf(16.0, 32.0, 64.0),
        stepsMeters = listOf(2.0, 1.0),
        maxSweeps = 8,
    ),
)

/** How the model coach decides (FBBD-514). */
@Suppress("LongParameterList") // Each is one setting of the loop.
class ModelOptions(
    val study: StudyOptions = LiveStudy,
    /** The passes of a complex a study looks at: the latest this many. */
    val studyPasses: Int = 6,
    /** A pass this much slower than the middle one was not a pass at his pace (traffic, a slow lap). */
    val slowPassShare: Double = 1.1,
    /** A change counts as made when the car moved this share of what was asked, the right way. */
    val doneShare: Double = 0.5,
    /** A pass entered this much faster or slower than the passes before says nothing about the change. */
    val entrySpeedShare: Double = 0.07,
    /** A task not made on this many passes is given up for today. */
    val maxAttempts: Int = 3,
    /** The cue comes this long before the change starts. */
    val leadSeconds: Double = 3.0,
    /** A result is taken up this long after the lap that asked for it: live and replay then agree. */
    val applyDelayMicros: Long = 30_000_000,
)

/**
 * The work after one lap (FBBD-514), done off the coach's own thread: everything it needs is in
 * it, and it changes nothing.
 */
@Suppress("LongParameterList") // Everything one lap's work needs, so it shares nothing.
class ModelJob(
    val ticket: Int,
    val epoch: Int,
    val lap: Int,
    val tMicros: Long,
    val model: ModelLap,
    /** The last two laps' drive, in the venue's metres. */
    val samples: DrivenSamples,
    /** The passes known so far, by complex. */
    val passes: Map<Int, List<CorridorPass>>,
    val muted: Set<Int>,
    val conditions: String,
    val geometry: String,
    val active: ModelTask?,
    val attempts: Int,
    /** Whether the active task's cue was given on the lap just driven. */
    val asked: Boolean,
    val heard: Boolean,
    val blocked: Set<String>,
    val nextTaskId: Int,
)

/** What a job found. [task] is the one to work on from now, or null with the [reason] there is none. */
@Suppress("LongParameterList") // Everything one lap's work found.
class ModelAnswer(
    val ticket: Int,
    val epoch: Int,
    val lap: Int,
    val passes: Map<Int, List<CorridorPass>>,
    val result: ModelResult?,
    val task: ModelTask?,
    val kept: Boolean,
    val reason: String,
    val blocked: Set<String>,
    val car: CarModel?,
    /** One line per complex studied, for the log. */
    val studied: List<String>,
)

/** Does [job]: reads the lap's passes, judges the task that was open, and chooses the next one. */
@Suppress("CyclomaticComplexMethod") // One lap's work in its order: read, judge, keep or choose.
fun runModelJob(job: ModelJob, cars: CarModelSource, options: ModelOptions): ModelAnswer {
    val fresh = mutableMapOf<Int, CorridorPass>()
    val read = job.model.complexes.associate { complex ->
        val known = job.passes[complex.index].orEmpty()
        val after = known.lastOrNull()?.timesSeconds?.first() ?: Double.NEGATIVE_INFINITY
        val new = corridorPasses(complex.stretch, job.samples)
            .filter { it.timesSeconds.first() > after + SamePassSeconds }
        new.lastOrNull()?.let { fresh[complex.index] = it }
        complex.index to (known + new).takeLast(MaxKeptPasses)
    }
    val car = cars.from(job.samples)
    val result = job.active?.let { judge(it, job, fresh[it.complex], options) }
    // A change made and faster: his line through that complex is a new one; only passes on it count from now.
    val changed = result?.takeIf { it.outcome == ModelOutcome.DoneFaster }?.let { job.active?.complex }
    val passes = read.mapValues { (complex, known) -> if (complex == changed) listOfNotNull(fresh[complex]) else known }
    var blocked = job.blocked
    val active = job.active
    val attempts = job.attempts + if (job.asked) 1 else 0
    val gaveUp = active != null && result != null && result.outcome != ModelOutcome.DoneFaster &&
        (result.outcome == ModelOutcome.DoneNoGain || attempts >= options.maxAttempts)
    if (active != null && gaveUp) blocked = blocked + active.key
    val stale = active != null && car != null && active.versions.car != car.version
    val keep = active != null && result != null && !gaveUp && !stale && result.outcome != ModelOutcome.DoneFaster
    val choice = if (keep) Choice(active, "repeat", emptyList()) else choose(job, passes, car, blocked, options)
    return ModelAnswer(
        job.ticket, job.epoch, job.lap, passes, result, choice.task, keep, choice.reason, blocked, car, choice.studied,
    )
}

/** The pass [pass] (the newest through the task's complex, if any) against [task]. */
private fun judge(task: ModelTask, job: ModelJob, pass: CorridorPass?, options: ModelOptions): ModelResult {
    val complex = job.model.complexes[task.complex]
    fun result(outcome: ModelOutcome, moved: Double?, measured: Double?, reason: String) =
        ModelResult(task.id, job.lap, outcome, moved, task.predictedSeconds, measured, reason, job.heard)
    if (pass == null) return result(ModelOutcome.Inconclusive, null, null, "no_clean_pass")
    val span = complex.span
    val measured = task.baseSeconds - pass.seconds(span.from, span.horizon)
    // Where he was across the road over the middle half of the change, against where he used to be.
    val reach = max(1, task.halfStations / 2)
    val stations = (task.station - reach..task.station + reach).filter { it in 0 until pass.size }
    val across = stations.sumOf { pass.offsets[it] } / stations.size
    val moved = (across - task.baseOffsetMeters) * if (task.meters > 0) 1 else -1
    val entry = pass.speedsMps[span.from]
    return when {
        !job.asked -> result(ModelOutcome.Inconclusive, moved, measured, NotAsked)
        abs(entry - task.entryMps) > options.entrySpeedShare * task.entryMps ->
            result(ModelOutcome.Inconclusive, moved, measured, "entry_speed")
        moved < options.doneShare * abs(task.meters) -> result(ModelOutcome.NotDone, moved, measured, "old_line")
        measured > max(options.study.minChangeSeconds, task.errorSpreadSeconds) ->
            result(ModelOutcome.DoneFaster, moved, measured, "faster")
        else -> result(ModelOutcome.DoneNoGain, moved, measured, "no_gain_shown")
    }
}

private class Choice(val task: ModelTask?, val reason: String, val studied: List<String>)

/** The one change worth the most over every complex that can be studied; none with the reason why. */
// Each complex in turn: muted, too few passes, or studied.
@Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
private fun choose(
    job: ModelJob,
    passes: Map<Int, List<CorridorPass>>,
    car: CarModel?,
    blocked: Set<String>,
    options: ModelOptions,
): Choice {
    if (car == null || !car.known) return Choice(null, "car_unknown", emptyList())
    val versions = ModelVersions(job.geometry, job.model.layout.key, job.conditions, car.version)
    val lines = mutableListOf<String>()
    var best: ModelTask? = null
    var short = 0
    for (complex in job.model.complexes) {
        if (complex.index in job.muted) {
            lines += "complex=${complex.index} muted"
            continue
        }
        val used = atPace(passes[complex.index].orEmpty().takeLast(options.studyPasses), complex, options)
        val study = studyComplex(complex.stretch, complex.span, used, car.limits, options.study)
        if (study == null) {
            short++
            lines += "complex=${complex.index} passes=${used.size}"
            continue
        }
        lines += line(complex, study)
        val task = study.advised?.let { task(job, complex, study, versions) }?.takeIf { it.key !in blocked }
        // Two changes worth the same: the earlier complex, so the same laps always give the same task.
        val most = best?.predictedSeconds ?: Double.NEGATIVE_INFINITY
        if (task != null && task.predictedSeconds > most + SameGainSeconds) best = task
    }
    val reason = when {
        best != null -> "task"
        job.model.complexes.isEmpty() -> "no_complex"
        short == job.model.complexes.size - job.muted.size -> "too_few_passes"
        else -> "no_change_beats_error"
    }
    return Choice(best, reason, lines)
}

/** [passes] without those much slower than the middle one. */
private fun atPace(passes: List<CorridorPass>, complex: Complex, options: ModelOptions): List<CorridorPass> {
    if (passes.isEmpty()) return passes
    fun seconds(p: CorridorPass) = p.seconds(complex.span.from, complex.span.horizon)
    val middle = passes.map(::seconds).sorted()[passes.size / 2]
    return passes.filter { seconds(it) <= middle * options.slowPassShare }
}

private fun line(complex: Complex, study: ComplexStudy): String {
    fun s(v: Double?) = v?.let { ((it * Thousand).toLong() / Thousand).toString() } ?: "na"
    val change = study.change
    return "complex=${complex.index} passes=${study.passes} a_s=${s(study.actualSeconds)} " +
        "b_s=${s(study.pace.seconds)} c_s=${s(study.line.seconds)} share=${s(study.driverShare)} " +
        "change_m=${s(change?.bump?.meters)} at=${change?.bump?.station ?: "na"} " +
        "gain_s=${s(change?.gainSeconds)} cautious_s=${s(study.cautiousChangeSeconds)} " +
        "err_s=${s(study.error?.biasSeconds)}/${s(study.error?.spreadSeconds)} advised=${study.advised != null}"
}

private fun task(job: ModelJob, complex: Complex, study: ComplexStudy, versions: ModelVersions): ModelTask? {
    val change = study.advised
    val error = study.error
    if (change == null || error == null) return null
    val bump = change.bump
    val meters = job.model.stationMeters
    val lapMeters = ((complex.firstStation + bump.station) * meters) % job.model.lengthMeters
    val base = study.baseOffsets[bump.station]
    return ModelTask(
        id = job.nextTaskId, complex = complex.index, station = bump.station, halfStations = bump.halfStations,
        meters = bump.meters, lapMeters = lapMeters, halfMeters = bump.halfStations * meters,
        predictedSeconds = study.cautiousChangeSeconds ?: 0.0, fullSeconds = change.gainSeconds,
        errorBiasSeconds = error.biasSeconds, errorSpreadSeconds = error.spreadSeconds,
        baseSeconds = study.actualSeconds, entryMps = study.entryMps, baseOffsetMeters = base,
        versions = versions, lap = job.lap, words = words(complex, bump.station, bump.meters, base),
    )
}

/** The words for a move of [meters] at station [station] of [complex], from [base] metres left of the middle. */
internal fun words(complex: Complex, station: Int, meters: Double, base: Double): ModelWords {
    val k = complex.stretch.centre.curvature
    fun bent(i: Int) = abs(k[i]) > BendCurvature
    val before = (station downTo 0).firstOrNull(::bent)
    val after = (station until k.size).firstOrNull(::bent)
    val place = when {
        bent(station) -> ModelPlace.In
        before != null -> ModelPlace.After
        else -> ModelPlace.Before
    }
    val bend = if (place == ModelPlace.Before) after else before
    val towardsMiddle = abs(base + meters) < abs(base)
    return ModelWords(place, bend?.let { k[it] > 0 } ?: (meters > 0), meters > 0, towardsMiddle)
}

/** Passes that start within a second of each other are the same pass read twice. */
private const val SamePassSeconds = 1.0

/** More passes than this of one complex are history. */
private const val MaxKeptPasses = 12

/** Gains closer than a hundredth are the same gain. */
private const val SameGainSeconds = 0.01

/** A bend for the words: tighter than 200 m. */
private const val BendCurvature = 1 / 200.0

private const val Thousand = 1000.0
