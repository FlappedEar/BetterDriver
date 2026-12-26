package com.flappedear.betterdriver.analysis.coaching

import com.flappedear.betterdriver.analysis.AnalysisProvenance
import com.flappedear.betterdriver.analysis.confidence.MinimumSupportingLaps
import com.flappedear.betterdriver.analysis.corners.BrakingProvenanceInferred
import com.flappedear.betterdriver.analysis.corners.BrakingProvenanceMeasured
import com.flappedear.betterdriver.analysis.data.normalizedSpeedUnit
import com.flappedear.betterdriver.analysis.focus.FocusMetric
import com.flappedear.betterdriver.analysis.focus.PassValues
import com.flappedear.betterdriver.analysis.focus.median
import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.recorder.Provenance
import kotlinx.serialization.Serializable

/** Per-pass evidence for FBBD-540 changes. A missing measurement is never a zero. */
@Serializable
data class HistoryMeasure(val metric: String, val value: Double, val unit: String, val provenance: String) {
    init {
        require(value.isFinite() && unit.isNotBlank() && provenance.isNotBlank())
    }
}

private fun Provenance?.source() = when {
    this == null || this == Provenance.UNKNOWN -> null
    measured -> BrakingProvenanceMeasured
    else -> name.lowercase()
}

private fun pedal(method: String, channel: String?): String? = when (method) {
    BrakingProvenanceInferred -> BrakingProvenanceInferred
    BrakingProvenanceMeasured -> channel
    else -> null
}

/** Use the same observations and coverage checks as the comparison between passes. */
internal fun PassValues.historyMeasures(
    channels: AnalysisProvenance,
    relative: (Double) -> Double,
): List<HistoryMeasure> = buildList {
    fun keep(metric: FocusMetric, value: Double?, unit: String, source: String?) {
        if (value?.isFinite() == true && unit.isNotBlank() && source != null) {
            val point = metric == FocusMetric.BrakeRelease || metric == FocusMetric.ThrottlePickup
            add(HistoryMeasure(metric.code, if (point) relative(value) else value, unit, source))
        }
    }

    val brake = channels.brake.source()
    val throttle = channels.throttle.source()
    val pedals = if (brake != null && throttle != null && brake == throttle) brake else null
    keep(FocusMetric.EntrySpeed, entrySpeed, normalizedSpeedUnit(speedUnit), channels.speed.source())
    keep(FocusMetric.BrakeRelease, brakeReleaseMeters, "m", pedal(brakingProvenance, brake))
    keep(FocusMetric.BrakePressure, brakePressure, brakePressureUnit.trim(), brake)
    keep(FocusMetric.PeakDeceleration, peakDecelerationG, "g", channels.acceleration.source())
    keep(FocusMetric.Coasting, coastingSeconds, "s", pedal(coastingProvenance, pedals))
    keep(FocusMetric.ThrottlePickup, pickupMeters, "m", pedal(pickupProvenance, throttle))
}

private data class Sample(val measure: HistoryMeasure, val high: Boolean)

private fun CornerRecord.samples(metric: FocusMetric): List<Sample> = counted(this).mapNotNull { pass ->
    pass.measures.singleOrNull { it.metric == metric.code }?.let { Sample(it, pass.level == Confidence.HIGH) }
}

/** Prefer measured evidence. Keep the same unit and method throughout a follow-up check. */
internal fun measureShift(
    metric: FocusMetric,
    direction: Int,
    before: CornerRecord,
    after: CornerRecord,
    previous: MetricShift?,
): MetricShift? {
    val b = before.samples(metric)
    val a = after.samples(metric)
    val methods = b.map { it.measure.provenance to it.measure.unit }.distinct()
        .filter { previous == null || it == (previous.provenance to previous.unit) }
        .sortedByDescending { it.first == BrakingProvenanceMeasured }
    return methods.firstNotNullOfOrNull { (source, unit) ->
        fun matching(s: Sample) = s.measure.provenance == source && s.measure.unit == unit
        val left = b.filter(::matching)
        val right = a.filter(::matching)
        if (left.size < MinimumSupportingLaps || right.size < MinimumSupportingLaps) return@firstNotNullOfOrNull null
        MetricShift(
            metric, median(left.map { it.measure.value }), median(right.map { it.measure.value }), unit,
            direction, source == BrakingProvenanceMeasured && (left + right).all { it.high }, source,
        )
    }
}
