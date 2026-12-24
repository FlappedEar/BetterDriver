package com.flappedear.betterdriver.analysis.line

import com.flappedear.betterdriver.timing.steering.DynamicsEvent
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.SteeringPass
import com.flappedear.betterdriver.timing.steering.withUnwindObservation
import kotlinx.serialization.Serializable

/** A diagnostic on the recording's own clock, independent of which laps made the fastest pair. */
@Serializable
data class LineObservation(val segmentId: String, val lap: Int, val event: DynamicsEvent)

internal fun CornerAdvice.whileStable(pending: Boolean): CornerAdvice =
    if (pending) {
        CornerAdvice(steering = steering.filter { it == SteerAdvice.Less || it == SteerAdvice.Smoother }.take(1))
    } else {
        this
    }

internal data class LapWheel(val lap: Int, val wheel: SteeringPass, val atPace: Boolean)

/** A faster lap does not clear a later incident. Missing wheel coverage is inconclusive. */
internal fun List<LapWheel>.unresolved(): Boolean =
    lastOrNull { it.wheel.stabilityHold || (it.atPace && it.wheel.continuous) }?.wheel?.stabilityHold == true

internal fun List<LapWheel>.observations(segmentId: String, target: SteeringPass?): List<LineObservation> =
    flatMap { pass ->
        pass.wheel.withUnwindObservation(target).observations.map { LineObservation(segmentId, pass.lap, it) }
    }
