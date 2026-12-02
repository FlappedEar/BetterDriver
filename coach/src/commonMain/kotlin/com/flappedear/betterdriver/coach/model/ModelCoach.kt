package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.analysis.sim.CorridorPass
import com.flappedear.betterdriver.analysis.sim.DrivenSamples
import com.flappedear.betterdriver.timing.venue.LayoutMatcher
import com.flappedear.betterdriver.timing.venue.LayoutState
import com.flappedear.betterdriver.timing.venue.LayoutStatus
import com.flappedear.betterdriver.timing.venue.VenueFix
import com.flappedear.betterdriver.timing.venue.VenueGraph
import com.flappedear.betterdriver.timing.venue.VenueLayout
import com.flappedear.betterdriver.timing.venue.VenuePackage
import kotlin.math.hypot
import kotlin.math.max

/** One line of the model coach's record of a session: what it decided and why (FBBD-514). */
class ModelEvent(val tMicros: Long, val text: String)

/** A cue the model coach wants said now; in observation mode it is only written down. */
class ModelCue(val tMicros: Long, val task: ModelTask)

/** What one fix brought: lines for the session's record and at most one cue. */
class ModelOut(val events: List<ModelEvent>, val cue: ModelCue?)

/**
 * The model line's coaching loop (FBBD-514), the same code live and in replay. It follows the car
 * on the venue's map, and once today's layout is decided reads each lap's passes through every
 * complex; after each lap one [ModelJob] goes to [work], which may answer at once (replay) or from
 * another thread through the platform's own hand-over (live). An answer is taken up at the first
 * fix [ModelOptions.applyDelayMicros] after the lap ended, so both give the same record; one that
 * is not there by then is given up and, arriving later, changes nothing. So does one worked out
 * for a layout, conditions or map the car is no longer on.
 *
 * At most one task is open. It is dropped at once when the position or the layout is lost or the
 * conditions change. [speak] false is observation mode: every decision is recorded and nothing is
 * said.
 *
 * Not thread-safe: [fix], [conditions] and [deliver] are called on the coach's one thread.
 */
@Suppress("TooManyFunctions") // One loop, one step each.
class ModelCoach(
    venue: VenuePackage,
    private val options: ModelOptions = ModelOptions(),
    private val speak: Boolean = false,
    private val work: (ModelJob) -> Unit,
) {
    private val graph = VenueGraph(venue)
    private val matcher = LayoutMatcher(graph)
    private val geometry = venue.geometryVersion

    private var lap: ModelLap? = null

    /** The layout the car left the venue on, and the matcher's epoch then (FBBD-525); null while on it. */
    private class Away(val layout: VenueLayout, val epoch: Int)

    private var away: Away? = null
    private var epoch = 0
    private var conditions = "unknown"
    private var laps = 0
    private var lastMeters: Double? = null

    private val t = ArrayList<Double>()
    private val x = ArrayList<Double>()
    private val y = ArrayList<Double>()
    private val v = ArrayList<Double>()
    private var lapStartIndex = 0

    private var passes: Map<Int, List<CorridorPass>> = emptyMap()
    private var blocked: Set<String> = emptySet()
    private var nextTicket = 1
    private var nextTaskId = 1
    private var pending: Pending? = null

    /** The task open now, if any. */
    var task: ModelTask? = null
        private set
    private var attempts = 0
    private var cueGiven = false
    private var held = false

    private val events = ArrayList<ModelEvent>()

    private class Pending(val job: ModelJob, var answer: ModelAnswer? = null)

    /** The conditions are [key] now ("dry", "wet"): a target from other conditions is no target. */
    fun conditions(key: String, tMicros: Long): List<ModelEvent> {
        if (key != conditions) {
            val was = conditions
            conditions = key
            // The first word on the conditions invalidates nothing: nothing was worked out before it.
            if (was != "unknown") restart(tMicros, "conditions")
        }
        return drain()
    }

    /** An answer from [work]; taken up by a later [fix]. */
    fun deliver(answer: ModelAnswer) {
        pending?.takeIf { it.job.ticket == answer.ticket }?.answer = answer
    }

    /**
     * A fix of the recording. [voiceFree] false: something else is being said now, so a cue due
     * waits for the next fix while it still fits.
     */
    fun fix(tMicros: Long, lat: Double, lon: Double, speedMps: Double?, voiceFree: Boolean = true): ModelOut {
        val state = matcher.onFix(VenueFix(tMicros, lat, lon, speedMps, null))
        follow(state, tMicros)
        val model = lap
        val meters = model?.let { m -> state.position?.let(m::lapMeters) }
        var cue: ModelCue? = null
        if (model != null) {
            sample(tMicros, lat, lon, speedMps)
            if (state.lost && !held) hold(tMicros, "position_lost")
            if (meters != null) {
                val last = lastMeters
                if (last != null && last > model.lengthMeters * LateShare && meters < model.lengthMeters * EarlyShare) {
                    lapEnded(model, state, tMicros)
                }
                lastMeters = meters
                cue = cueAt(model, meters, tMicros, voiceFree)
            }
        }
        takeUp(tMicros)
        return ModelOut(drain(), cue)
    }

    /** The layout as the matcher has it now: a new lap model when it is decided, none when it is lost. */
    private fun follow(state: LayoutState, tMicros: Long) {
        val decided = state.layout?.takeIf { state.status == LayoutStatus.Decided }
        val model = lap
        val gone = decided == null || decided != model?.layout || state.changed
        if (model != null && gone) leave(model, decided, state, tMicros)
        if (lap == null && decided != null) {
            val was = away
            away = null
            if (was != null && (was.layout != decided || was.epoch != state.epoch)) restart(tMicros, "layout_changed")
            lap = ModelLap.of(graph, decided)
            epoch++
            lastMeters = null
            val made = lap
            events += ModelEvent(
                tMicros,
                "layout=${decided.text()} geom=$geometry complexes=${made?.complexes?.size ?: 0} " +
                    "lap_m=${made?.lengthMeters?.toLong() ?: 0} mode=${if (speak) "speak" else "observe"}",
            )
        }
    }

    /**
     * The layout of [model] is no longer the one driven. Off the venue on the layout still decided
     * (a reset, a tow, the pits; FBBD-525) the open task goes, but the passes driven so far stay for
     * when he is back on the same layout; any other change starts again.
     */
    private fun leave(model: ModelLap, decided: VenueLayout?, state: LayoutState, tMicros: Long) {
        lap = null
        val off = decided == null && !state.changed && state.status == LayoutStatus.Off &&
            state.layout == model.layout
        if (off) {
            away = Away(model.layout, state.epoch)
            pause(tMicros)
        } else {
            restart(tMicros, if (decided == null) "layout_lost" else "layout_changed")
        }
    }

    /**
     * The car left the venue with the layout still decided (FBBD-525): the open task is dropped, as on
     * any loss of the car's place, and this lap's drive with it; the passes, the laps counted and the
     * changes given up on stay, so back on the same layout the model does not count from lap 1 again.
     */
    private fun pause(tMicros: Long) {
        epoch++
        task?.let { events += ModelEvent(tMicros, "invalidated id=${it.id} reason=layout_lost") }
        events += ModelEvent(tMicros, "paused reason=off_venue laps=$laps")
        task = null
        attempts = 0
        pending = null
        cueGiven = false
        held = false
        lastMeters = null
        clearSamples()
    }

    /** Everything worked out so far is for a track, a day or a car that is no more: start again. */
    private fun restart(tMicros: Long, reason: String) {
        away = null
        epoch++
        task?.let { events += ModelEvent(tMicros, "invalidated id=${it.id} reason=$reason") }
        if (task == null) events += ModelEvent(tMicros, "restart reason=$reason")
        task = null
        attempts = 0
        passes = emptyMap()
        blocked = emptySet()
        pending = null
        laps = 0
        lastMeters = null
        clearSamples()
    }

    /** No cue for the rest of this lap: the car is not where the task thinks it is. */
    private fun hold(tMicros: Long, reason: String) {
        held = true
        task?.let { events += ModelEvent(tMicros, "held id=${it.id} reason=$reason") }
    }

    private fun sample(tMicros: Long, lat: Double, lon: Double, speedMps: Double?) {
        val p = graph.frame.toXy(lat, lon)
        val seconds = tMicros / MicrosPerSecond
        val moving = t.isNotEmpty() && seconds > t.last()
        val speed = speedMps ?: if (moving) hypot(p.x - x.last(), p.y - y.last()) / (seconds - t.last()) else 0.0
        t += seconds
        x += p.x
        y += p.y
        v += speed
    }

    private fun clearSamples() {
        t.clear()
        x.clear()
        y.clear()
        v.clear()
        lapStartIndex = 0
    }

    /** The car came round: the last two laps' drive goes to be worked on, unless the lap before still is. */
    private fun lapEnded(model: ModelLap, state: LayoutState, tMicros: Long) {
        laps++
        val open = task
        if (pending != null) {
            events += ModelEvent(tMicros, "skipped lap=$laps reason=still_working")
        } else {
            val samples = DrivenSamples(t.toDoubleArray(), x.toDoubleArray(), y.toDoubleArray(), v.toDoubleArray())
            val muted = model.complexes.filter { model.muted(it, state.mutedZones) }.map { it.index }.toSet()
            val job = ModelJob(
                nextTicket++, epoch, laps, tMicros, model, samples, passes, muted, conditions, geometry,
                open, attempts, asked = open != null && cueGiven && !held, heard = speak && cueGiven && !held,
                blocked = blocked, nextTaskId = nextTaskId,
            )
            pending = Pending(job)
            work(job)
        }
        // Keep this lap for the next job: a complex may lie across the start.
        val from = lapStartIndex
        repeat(from) {
            t.removeAt(0)
            x.removeAt(0)
            y.removeAt(0)
            v.removeAt(0)
        }
        lapStartIndex = t.size
        cueGiven = false
        held = false
    }

    /** The pending job's answer, once its time has come. */
    private fun takeUp(tMicros: Long) {
        val p = pending?.takeIf { tMicros >= it.job.tMicros + options.applyDelayMicros } ?: return
        pending = null
        val answer = p.answer
        when {
            answer == null -> events += ModelEvent(tMicros, "late ticket=${p.job.ticket} lap=${p.job.lap}: given up")
            answer.epoch != epoch ->
                events += ModelEvent(tMicros, "stale ticket=${answer.ticket} lap=${answer.lap}: dropped")
            else -> apply(answer, tMicros)
        }
    }

    private fun apply(answer: ModelAnswer, tMicros: Long) {
        passes = answer.passes
        blocked = answer.blocked
        for (line in answer.studied) events += ModelEvent(tMicros, "study lap=${answer.lap} $line")
        answer.result?.let { events += ModelEvent(tMicros, resultText(it)) }
        val next = answer.task
        // A lap he was not asked on is no attempt.
        attempts = if (!answer.kept) 0 else attempts + if (answer.result?.reason == NotAsked) 0 else 1
        if (next != null && !answer.kept) {
            nextTaskId = max(nextTaskId, next.id + 1)
            events += ModelEvent(tMicros, taskText(next))
        } else if (next == null) {
            events += ModelEvent(tMicros, "decision=none lap=${answer.lap} reason=${answer.reason}")
        }
        task = next
        // A task taken up mid-lap is asked from the next time round: this lap's pass is already under way.
        if (!answer.kept) cueGiven = false
    }

    /** The task's cue, when the car is [ModelOptions.leadSeconds] before the change starts; once a lap. */
    private fun cueAt(model: ModelLap, meters: Double, tMicros: Long, voiceFree: Boolean): ModelCue? {
        // Nothing is said over a phrase still playing: the cue waits while it still fits.
        val open = task?.takeIf { !cueGiven && !held && (voiceFree || !speak) }
        val start = (open?.lapMeters ?: 0.0) - (open?.halfMeters ?: 0.0)
        val ahead = ((start - meters) % model.lengthMeters + model.lengthMeters) % model.lengthMeters
        val lead = max(MinLeadMeters, (v.lastOrNull() ?: 0.0) * options.leadSeconds)
        // Too far to say it yet; or too close to say it in time (a task taken up just before its place).
        if (open == null || ahead > lead || ahead < lead * LateCueShare) return null
        cueGiven = true
        val mode = if (speak) "said" else "observed"
        val text = "cue id=${open.id} $mode ahead_m=${ahead.toLong()} text=\"${open.words.english}\""
        events += ModelEvent(tMicros, text)
        return if (speak) ModelCue(tMicros, open) else null
    }

    private fun drain(): List<ModelEvent> {
        if (events.isEmpty()) return emptyList()
        return events.toList().also { events.clear() }
    }

    private companion object {
        const val MicrosPerSecond = 1e6

        /** A lap ends when the car goes from its last tenth to its first tenth. */
        const val LateShare = 0.9
        const val EarlyShare = 0.1

        /** A cue with less than this share of its lead time left is not started: he could not act on it. */
        const val LateCueShare = 0.6

        /** A cue is never closer than this to its change. */
        const val MinLeadMeters = 20.0
    }
}

private fun ms(seconds: Double?): String = seconds?.let { ((it * Thousand).toLong() / Thousand).toString() } ?: "na"

/** The record's line for a task given: its origin, what it asks, what it is predicted worth, what it stands on. */
internal fun taskText(task: ModelTask): String =
    "decision=task origin=model id=${task.id} lap=${task.lap} complex=${task.complex} " +
        "at_m=${task.lapMeters.toLong()} move_m=${ms(task.meters)} " +
        "predicted_s=${ms(task.predictedSeconds)} full_s=${ms(task.fullSeconds)} " +
        "err_s=${ms(task.errorBiasSeconds)}/${ms(task.errorSpreadSeconds)} geom=${task.versions.geometry} " +
        "layout=${task.versions.layout} cond=${task.versions.conditions} car=${task.versions.car} " +
        "text=\"${task.words.english}\""

/** The record's line for a pass judged: the prediction and the measurement side by side, never one for the other. */
internal fun resultText(result: ModelResult): String =
    "result id=${result.taskId} lap=${result.lap} outcome=${result.outcome.name} reason=${result.reason} " +
        "moved_m=${ms(result.movedMeters)} predicted_s=${ms(result.predictedSeconds)} " +
        "measured_s=${ms(result.measuredSeconds)} heard=${result.heard}"

private const val Thousand = 1000.0

/** The reason of a pass that was not judged because the cue was not given on it. */
internal const val NotAsked = "not_asked"
