package com.flappedear.betterdriver.timing.steering

import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Observation hypotheses, never a command to the speech engine (FBBD-571). */
@Serializable
enum class CornerPhase { Entry, Middle, Exit }

@Serializable
enum class DynamicsKind { Understeer, Oversteer, OppositeLock, Corrections, LateUnwind }

@Serializable
enum class PossibleCause { Braking, Lift, Acceleration, Unknown }

@Serializable
enum class Support { Low, Moderate }

@Serializable
enum class Intensity { Mild, Marked }

@Serializable
data class DynamicsEvidence(
    val wheelDeg: Double,
    val wheelRateDps: Double? = null,
    val curvaturePerMeter: Double? = null,
    val speedKmh: Double? = null,
    val excessDeg: Double? = null,
    val rotationExcessDps: Double? = null,
    val bodyCourseDeg: Double? = null,
    val throttleChangePct: Double? = null,
    val speedChangeKmh: Double? = null,
    val rearFrontKmh: Double? = null,
    val corrections: Int? = null,
    val lateMeters: Double? = null,
    val channels: MotionFrame? = null,
    val geometry: SteeringModel? = null,
)

@Serializable
data class DynamicsEvent(
    val kind: DynamicsKind,
    val phase: CornerPhase,
    val startUs: Long,
    val alongMeters: Double,
    val durationUs: Long,
    val intensity: Intensity,
    val evidence: DynamicsEvidence,
    val support: Support,
    val cause: PossibleCause = PossibleCause.Unknown,
    /** Review text only. At most one proposal for a pass, even when observations overlap. */
    val proposal: String? = null,
)

private const val MarkedDurationUs = 400_000L
private const val MarkedWheelDeg = 25.0
private const val MarkedRateDps = 180.0
private const val MarkedDelayMeters = 12.0
private const val PhaseRadiusMeters = 8.0
private const val UsPerSecond = 1_000_000.0

internal fun phaseAt(along: Double, apex: Double): CornerPhase = when {
    along < apex - PhaseRadiusMeters -> CornerPhase.Entry
    along > apex + PhaseRadiusMeters -> CornerPhase.Exit
    else -> CornerPhase.Middle
}

internal fun intensity(duration: Long, evidence: DynamicsEvidence): Intensity {
    val marked = duration >= MarkedDurationUs || abs(evidence.wheelRateDps ?: 0.0) >= MarkedRateDps ||
        (evidence.excessDeg ?: 0.0) >= MarkedWheelDeg || (evidence.lateMeters ?: 0.0) >= MarkedDelayMeters
    return if (marked) Intensity.Marked else Intensity.Mild
}

internal fun List<SteerSample>.wheelRate(run: IntRange): Double? =
    (maxOf(1, run.first)..run.last).mapNotNull { i ->
        val a = this[i - 1]
        val b = this[i]
        val t = a.readingTime
        val u = b.readingTime
        val dt = if (t != null && u != null) u - t else 0L
        if (dt in 1..MaxFrameGapUs && consecutive(a, b)) {
            (b.angle() - a.angle()) * UsPerSecond / dt
        } else {
            null
        }
    }.filter { it.isFinite() }.maxByOrNull { abs(it) }

internal fun SteerSample.angle(): Double = motion?.get(MotionAxis.WheelDeg)?.value ?: wheelDeg

private val priority = listOf(
    DynamicsKind.Oversteer, DynamicsKind.OppositeLock, DynamicsKind.Corrections,
    DynamicsKind.Understeer, DynamicsKind.LateUnwind,
)

/** Only the highest-priority observation proposes text. No proposal ever asks for more speed. */
internal fun selectProposal(events: List<DynamicsEvent>): List<DynamicsEvent> {
    val ordered = events.sortedBy { it.startUs }
    val chosen = ordered.minByOrNull { priority.indexOf(it.kind) }
    return ordered.map { it.copy(proposal = if (it === chosen) it.description() else null) }
}

private fun DynamicsEvent.description(): String {
    val where = when (phase) {
        CornerPhase.Entry -> "Na wejściu"
        CornerPhase.Middle -> "W środku zakrętu"
        CornerPhase.Exit -> "Na wyjściu"
    }
    val observation = when (kind) {
        DynamicsKind.Understeer -> "wzrósł skręt bez podobnej zmiany toru jazdy. Możliwa podsterowność."
        DynamicsKind.Corrections -> "wystąpiło kilka korekt kierownicą. Sprawdź płynność skrętu."
        DynamicsKind.LateUnwind -> "prostowanie kierownicy zaczęło się później niż we wzorcu."
        DynamicsKind.OppositeLock -> "wystąpiła kontra. Przyczyna nieustalona."
        DynamicsKind.Oversteer -> when (cause) {
            PossibleCause.Braking -> "możliwy uślizg tyłu przy hamowaniu. Sprawdź przebieg hamowania."
            PossibleCause.Lift -> "możliwy uślizg tyłu po odpuszczeniu gazu. Sprawdź moment odpuszczenia."
            PossibleCause.Acceleration -> "możliwy uślizg tyłu przy przyspieszaniu. Sprawdź płynność dodawania gazu."
            PossibleCause.Unknown -> "możliwy uślizg tyłu. Przyczyna nieustalona."
        }
    }
    return "$where $observation"
}
