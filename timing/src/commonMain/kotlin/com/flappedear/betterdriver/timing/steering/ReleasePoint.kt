package com.flappedear.betterdriver.timing.steering

import kotlinx.serialization.Serializable

/** Actual timestamps retained only across the final, continuous approach to wheel release. */
@Serializable
data class ReleasePoint(val along: Double, val us: Long, val wheel: Double)

internal fun List<SteerSample>.releaseTrace(unwind: Int?): List<ReleasePoint> {
    if (unwind == null || this[unwind].readingTime == null) return emptyList()
    val result = mutableListOf<ReleasePoint>()
    for (i in unwind downTo 0) {
        val p = this[i]
        val t = p.tMicros
        val inRange = this[unwind].along - p.along <= MaxUnwindMeters
        val connected = i == unwind || consecutive(p, this[i + 1])
        val valid = inRange && connected
        if (t == null || p.readingTime == null || !valid) break
        result += ReleasePoint(p.along, t, p.angle())
    }
    return result
}

/** Compare a measured opening point even if this was the quicker pass. Never infer a duration over a gap. */
fun SteeringPass.withUnwindObservation(target: SteeringPass?): SteeringPass {
    val reference = target?.unwindAt
    val delay = if (reference != null && unwindAt != null) {
        (unwindAt - reference).takeIf { it >= UnwindToleranceMeters }
    } else {
        null
    }
    val start = reference?.let { at -> release.firstOrNull { it.along <= at } }
    val end = release.firstOrNull()
    if (start == null || end == null || delay == null) return this
    val duration = end.us - start.us
    val evidence = DynamicsEvidence(wheelDeg = start.wheel, lateMeters = delay)
    val late = DynamicsEvent(
        DynamicsKind.LateUnwind, CornerPhase.Exit, start.us, start.along, duration, intensity(duration, evidence),
        evidence, Support.Low,
    )
    val other = observations.filterNot { it.kind == DynamicsKind.LateUnwind }
    return copy(observations = selectProposal(other + late))
}
