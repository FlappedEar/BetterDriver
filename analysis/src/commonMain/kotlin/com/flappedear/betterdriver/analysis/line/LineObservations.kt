package com.flappedear.betterdriver.analysis.line

import com.flappedear.betterdriver.timing.steering.DynamicsEvent
import com.flappedear.betterdriver.timing.steering.SteeringPass
import com.flappedear.betterdriver.timing.steering.withUnwindObservation
import kotlinx.serialization.Serializable

/** A diagnostic on the recording's own clock, independent of which laps made the fastest pair. */
@Serializable
data class LineObservation(val segmentId: String, val lap: Int, val event: DynamicsEvent)

internal data class LapWheel(val lap: Int, val wheel: SteeringPass)

internal fun List<LapWheel>.observations(segmentId: String, target: SteeringPass?): List<LineObservation> =
    flatMap { pass ->
        pass.wheel.withUnwindObservation(target).observations.map { LineObservation(segmentId, pass.lap, it) }
    }
