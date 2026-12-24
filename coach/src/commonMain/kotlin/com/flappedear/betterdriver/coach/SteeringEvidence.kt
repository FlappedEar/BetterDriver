package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.pushDifference

/**
 * A recorded time is independent of evidence for the requested change. A legacy "improved" bit
 * cannot establish that the wheel was compared using the right car, even for a two-part cue.
 */
internal fun Cue.canJudgeSteering(after: CornerPass): Boolean {
    val steering = asked.filterIsInstance<Advice.Steer>().map { it.what }
    // The old cue inferred throttle technique from the presence or absence of opposite lock.
    if (SteerAdvice.Less !in steering || SteerAdvice.Oversteer in steering) {
        return SteerAdvice.Oversteer !in steering
    }
    val original = before?.steering
    val aim = target?.steering
    val next = after.steering
    return original != null && aim != null && next != null &&
        original.pushDifference(aim) != null && original.pushDifference(next) != null
}

/** Null when the requested movement cannot be judged. The time gain is still available. */
val CueResult.execution: Boolean? get() = improved.takeIf { cue.canJudgeSteering(after) }

internal val Cue.noSteeringData: String
    get() {
        val rear = asked.any { it is Advice.Steer && it.what == SteerAdvice.Oversteer }
        return when (language) {
            CoachLanguage.Polish -> if (rear) "Brak danych o nadsterowności" else "Brak danych o podsterowności"
            CoachLanguage.English -> if (rear) "No oversteer data" else "No understeer data"
        }
    }
