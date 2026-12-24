package com.flappedear.betterdriver.timing.steering

import kotlin.math.abs

private const val MinimumSpeedKmh = 25.0
private const val MinimumBend = 0.003
private const val EarlierUs = 650_000L
private const val MinRotationSamples = 3
private const val MinResponseG = 0.15
private const val Gravity = 9.80665
private const val KmhPerMps = 3.6

/** No timing target or lap rank is part of the detector. The apex is the measured slow point. */
internal class DynamicsDetector(
    private val samples: List<SteerSample>,
    private val side: Double,
    private val apex: Double,
    private val pass: SteeringPass,
    private val start: Int,
) {
    private val end = turnEnd(samples, side, start)
    private val wheel = cleanWheel(samples, side)

    fun observe(): List<DynamicsEvent> {
        if (samples.none { it.tMicros != null } || end <= start) return emptyList()
        val locks = oppositeLock(samples, side, start)
        val observations = locks.mapNotNull { lockEvent(it) }.toMutableList()
        val model = pass.model
        if (model != null) observations += frontEvents(model)
        correctionEvent()?.let { observations += it }
        return selectProposal(observations)
    }

    private fun event(
        kind: DynamicsKind,
        run: IntRange,
        evidence: DynamicsEvidence,
        support: Support = Support.Low,
        cause: PossibleCause = PossibleCause.Unknown,
    ): DynamicsEvent? {
        val first = samples[run.first]
        val t = first.tMicros
        val last = samples[run.last].tMicros
        if (t == null || last == null) return null
        val duration = last - t
        return DynamicsEvent(
            kind, phaseAt(first.along, apex), t, first.along, duration, intensity(duration, evidence),
            evidence, support, cause,
        )
    }

    private fun base(run: IntRange, index: Int): DynamicsEvidence {
        val p = samples[index]
        return DynamicsEvidence(
            wheelDeg = p.angle(), wheelRateDps = samples.wheelRate(run),
            curvaturePerMeter = p.bendPerMeter?.takeIf { it.isFinite() },
            speedKmh = p.speedKmh?.takeIf { it.isFinite() }, rearFrontKmh = p.axleDifference(),
            channels = p.motion,
        )
    }

    private fun enoughPackets(part: IntRange, axis: MotionAxis): Boolean {
        val times = part.mapNotNull { samples[it].packetTime(axis) }.distinct()
        val spread = times.size >= MinRotationSamples && times.last() - times.first() >= MinHoldUs
        return spread && times.zipWithNext().all { (a, b) -> b - a in 1..MaxFrameGapUs }
    }

    /** Do not splice partial confirmations from different channels or repeat one course packet. */
    private fun corroboration(run: IntRange, response: Map<Int, RotationEvidence>): IntRange? {
        val axes = listOf(MotionAxis.YawDps, MotionAxis.DeviceZDps, MotionAxis.BodyDeg)
        return axes.flatMap { axis ->
            runs(samples, run) { response.getValue(it).supports(axis) }.filter { part ->
                val course = axis != MotionAxis.BodyDeg || enoughPackets(part, MotionAxis.CourseDeg)
                course && enoughPackets(part, axis)
            }
        }.minByOrNull { it.first }
    }

    private fun lockEvent(run: IntRange): DynamicsEvent? {
        val sign = samples.gyroSign(start, run.first)
        val response = run.associateWith { samples[it].rotation(side, sign) }
        val supported = corroboration(run, response)
        val at = supported?.first ?: run.first
        val body = response.getValue(at)
        val pedals = samples.pedals(at)
        val evidence = base(supported ?: run, at).copy(
            rotationExcessDps = body.excessDps, bodyCourseDeg = body.slipDeg,
            throttleChangePct = pedals.throttleDelta, speedChangeKmh = pedals.speedDelta,
        )
        return if (supported == null) {
            event(DynamicsKind.OppositeLock, run, evidence)
        } else {
            event(DynamicsKind.Oversteer, supported, evidence, Support.Moderate, pedals.cause)
        }
    }

    /** Compare against the same car earlier in this bend. Normal steady load is not an event. */
    private fun frontEvents(model: SteeringModel): List<DynamicsEvent> {
        val excess = samples.map { it.excess(side, model) }
        val episodes = runs(samples, start..end) { (excess[it] ?: 0.0) >= PushToleranceDeg }
        return episodes.filter { sustained(samples, it) }.mapNotNull { run ->
            val peak = run.maxByOrNull { excess[it] ?: 0.0 } ?: return@mapNotNull null
            val high = excess[peak] ?: return@mapNotNull null
            if (!rose(run.first, peak, high, excess)) return@mapNotNull null
            val evidence = base(run, peak).copy(excessDeg = high, geometry = model)
            val support = if (samples[peak].lateralAgrees(side)) Support.Moderate else Support.Low
            event(DynamicsKind.Understeer, run, evidence, support)
        }
    }

    private fun rose(first: Int, peak: Int, high: Double, excess: List<Double?>): Boolean {
        val now = samples[first].tMicros ?: return false
        var i = first
        while (i > start && consecutive(samples[i - 1], samples[i])) {
            val t = samples[i - 1].tMicros
            if (t == null || now - t > EarlierUs) break
            i--
        }
        // GNSS curvature is smoothed over ten metres. At an ordinary turn-in the wheel can lead it.
        // Require an established, sustained lower load in this same bend before accepting a rise.
        return runs(samples, i until first) { k ->
            val before = excess[k]
            before != null && high - before >= PushToleranceDeg && wheel[peak] - wheel[k] >= PushToleranceDeg
        }.any { sustained(samples, it) }
    }

    /** Count distinct ease-and-reapply cycles in a continuous turn, including after peak lock. */
    private fun correctionEvent(): DynamicsEvent? {
        val turns = correctionCycles(samples, wheel, start..end)
        val range = turns.firstOrNull { it.count >= ExtraCorrections } ?: return null
        val span = range.start..range.end
        val evidence = base(span, span.first).copy(corrections = range.count)
        return event(DynamicsKind.Corrections, span, evidence)
    }
}

private fun SteerSample.excess(side: Double, model: SteeringModel): Double? {
    val bend = bendPerMeter?.times(side)
    val speed = speedKmh ?: return null
    val known = bend != null && bend >= MinimumBend && speed.isFinite() && speed >= MinimumSpeedKmh
    return if (known && bend != null && readingTime != null) {
        (angle() * side - wheelForBend(bend, model.ratio, model.wheelbaseMeters)).takeIf { it.isFinite() }
    } else {
        null
    }
}

/** A GPS-derived or fused acceleration shares its source with curvature and never raises support. */
private fun SteerSample.lateralAgrees(side: Double): Boolean {
    val g = direct(MotionAxis.LeftG, MotionSource.Inertial)
    val speed = speedKmh?.div(KmhPerMps)
    val bend = bendPerMeter
    if (g == null || speed == null || bend == null) return false
    val expected = speed * speed * bend / Gravity
    return g * side >= MinResponseG && abs(g - expected) <= MinResponseG
}
