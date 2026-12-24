package com.flappedear.betterdriver.analysis.line

import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.pushDifference

/**
 * Stored session and day plans can contain Less already computed using the old implicit geometry.
 * Keep the plan and all its independent readings even when the original session is unavailable.
 */
internal fun LinePlan.withVerifiedSteering(): LinePlan = copy(corners = corners.map { it.withVerifiedSteering() })

private fun PlanCorner.withVerifiedSteering(): PlanCorner {
    val comparable = target.steering?.let { reference.steering?.pushDifference(it) } != null
    val safeAdvice = if (comparable || SteerAdvice.Less !in advice.steering) {
        advice
    } else {
        advice.copy(steering = advice.steering.filterNot { it == SteerAdvice.Less })
    }
    return copy(
        reference = reference.withVerifiedSteering(),
        target = target.withVerifiedSteering(),
        confirming = confirming?.withVerifiedSteering(),
        typical = typical?.withVerifiedSteering(),
        advice = safeAdvice,
    )
}

private fun PlanPass.withVerifiedSteering(): PlanPass {
    val wheel = steering ?: return this
    return if (wheel.model?.reliable == true) this else copy(steering = wheel.copy(pushDeg = null, model = null))
}
