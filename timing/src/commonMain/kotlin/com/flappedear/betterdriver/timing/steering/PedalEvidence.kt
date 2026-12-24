package com.flappedear.betterdriver.timing.steering

private const val HistoryUs = 450_000L
private const val MinHistoryUs = 150_000L
private const val BrakePct = 5.0
private const val BrakeBar = 3.0
private const val ThrottleStep = 15.0
private const val MovingKmh = 1.0
private const val AccelerationG = 0.05

/** A percentage and a pressure from the FR-S brake frame are the same piece of evidence. */
private fun SteerSample.braking(): Boolean? {
    val pct = direct(MotionAxis.BrakePct, MotionSource.Pedals)
    val pressure = direct(MotionAxis.BrakeBar, MotionSource.Pedals)
    return pct?.let { it >= BrakePct } ?: pressure?.let { it >= BrakeBar }
}

private fun SteerSample.throttle() = direct(MotionAxis.ThrottlePct, MotionSource.Pedals)

internal data class PedalEvidence(
    val throttleDelta: Double?,
    val speedDelta: Double?,
    val cause: PossibleCause,
)

private fun SteerSample.previousChange(earlier: SteerSample?): Pair<Double?, Double?> {
    val throttleDelta = earlier?.throttle()?.let { throttle()?.minus(it) }
    val speedDelta = earlier?.speedKmh?.let { speedKmh?.minus(it) }?.takeIf { it.isFinite() }
    return throttleDelta to speedDelta
}

internal fun List<SteerSample>.pedals(at: Int): PedalEvidence {
    val p = this[at]
    val now = p.tMicros ?: return PedalEvidence(null, null, PossibleCause.Unknown)
    var first = at
    while (first > 0 && consecutive(this[first - 1], this[first])) {
        val time = this[first - 1].tMicros
        if (time == null || now - time > HistoryUs) break
        first--
    }
    val prior = this[first].takeIf { now - (it.tMicros ?: now) >= MinHistoryUs }
    val (throttle, speed) = p.previousChange(prior)
    val braking = p.braking()
    val previousBrake = getOrNull(at - 1)?.takeIf { at > first }?.braking()
    val acceleration = p.direct(MotionAxis.ForwardG, MotionSource.Inertial)
    val cause = classifyPedals(braking?.takeIf { it == previousBrake }, throttle, speed, acceleration)
    return PedalEvidence(throttle, speed, cause)
}

private fun consistentChange(speed: Double?, g: Double?, sign: Double): Boolean =
    (speed != null || g != null) && (g == null || g * sign > AccelerationG) &&
        (speed == null || speed * sign > MovingKmh)

/** Brake state must be known, including for a lift. A throttle position alone does not imply acceleration. */
private fun classifyPedals(brake: Boolean?, change: Double?, speed: Double?, g: Double?): PossibleCause {
    val slowing = consistentChange(speed, g, -1.0)
    val accelerating = consistentChange(speed, g, 1.0)
    val throttle = change ?: 0.0
    return when {
        brake == true && slowing && kotlin.math.abs(throttle) < ThrottleStep -> PossibleCause.Braking
        brake == false && throttle <= -ThrottleStep && slowing -> PossibleCause.Lift
        brake == false && throttle >= ThrottleStep && accelerating -> PossibleCause.Acceleration
        else -> PossibleCause.Unknown
    }
}
