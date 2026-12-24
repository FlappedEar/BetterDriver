package com.flappedear.betterdriver.timing.steering

private const val HistoryUs = 450_000L
private const val MinHistoryUs = 150_000L
private const val BrakePct = 5.0
private const val BrakeBar = 3.0
private const val ThrottleStep = 15.0
private const val MinThrottlePackets = 4
private const val MovingKmh = 1.0
private const val AccelerationG = 0.05

/** A percentage and a pressure from the FR-S brake frame are the same piece of evidence. */
private fun SteerSample.braking(): Pair<Boolean, Long>? {
    val pct = direct(MotionAxis.BrakePct, MotionSource.Pedals)?.let { it >= BrakePct }
    val pressure = direct(MotionAxis.BrakeBar, MotionSource.Pedals)?.let { it >= BrakeBar }
    return when {
        pct != null && pressure != null && pct != pressure -> null
        pct != null -> packetTime(MotionAxis.BrakePct)?.let { pct to it }
        pressure != null -> packetTime(MotionAxis.BrakeBar)?.let { pressure to it }
        else -> null
    }
}

/** At least two distinct packets, with no intervening change of state. */
private fun List<SteerSample>.confirmedBrake(first: Int, at: Int): Boolean? {
    val (state, time) = this[at].braking() ?: return null
    val previous = (at - 1 downTo first).map { this[it].braking() }.firstOrNull { it?.second != time }
    return previous?.takeIf { it.first == state && time - it.second in 1..MaxFrameGapUs }?.first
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

/** A noisy throttle packet at either end of the history must not name a lift or power context. */
private fun List<SteerSample>.confirmedChange(first: Int, at: Int, delta: Double?): Double? {
    if (delta == null || kotlin.math.abs(delta) < ThrottleStep) return delta
    val axis = MotionAxis.ThrottlePct
    val distinct = (first..at).map { this[it] }.distinctBy { it.packetTime(axis) }
    val paired = distinct.size >= MinThrottlePackets
    val prior = distinct.getOrNull(1)?.throttle()
    val recent = distinct.getOrNull(distinct.lastIndex - 1)?.throttle()
    val other = if (paired && prior != null && recent != null) recent - prior else 0.0
    return delta.takeIf { it * other > 0.0 && kotlin.math.abs(other) >= ThrottleStep }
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
    val braking = confirmedBrake(first, at)
    val acceleration = p.direct(MotionAxis.ForwardG, MotionSource.Inertial)
    val verified = confirmedChange(first, at, throttle)
    val cause = if (verified == null && throttle != null) {
        PossibleCause.Unknown
    } else {
        classifyPedals(braking, verified, speed, acceleration)
    }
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
