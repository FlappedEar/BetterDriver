package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.ChannelDef
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.timing.steering.MotionAxis
import com.flappedear.betterdriver.timing.steering.MotionFrame
import com.flappedear.betterdriver.timing.steering.MotionReading
import com.flappedear.betterdriver.timing.steering.MotionSource
import com.flappedear.betterdriver.timing.steering.motionBinding

private const val HistoryUs = 2_000_000L
private const val HistoryLimit = 512

/** One instance per recording. Retain the source time even when several fixes see the same packet. */
internal class MotionReader(channels: Collection<ChannelDef>, pedal: Int?, steering: Int?) {
    private val bindings = channels.mapNotNull { def ->
        val binding = motionBinding(def.name, def.unit, def.provenance) ?: return@mapNotNull null
        when (binding.axis) {
            MotionAxis.ThrottlePct -> if (def.id != pedal) return@mapNotNull null
            MotionAxis.WheelDeg -> if (def.id != steering) return@mapNotNull null
            else -> Unit
        }
        def.id to binding
    }.toMap()
    private val history = mutableMapOf<Int, ArrayDeque<Pair<Long, Double>>>()

    fun read(set: SampleSet) {
        for (v in set.values) {
            if (v.channelId !in bindings) continue
            val packets = history.getOrPut(v.channelId) { ArrayDeque() }
            packets.addLast(set.tMicros to v.value)
            while (packets.size > HistoryLimit || packets.first().first < set.tMicros - HistoryUs) {
                packets.removeFirst()
            }
        }
    }

    fun frame(t: Long, fixAgeUs: Long): MotionFrame {
        val values = mutableMapOf<MotionAxis, MotionReading>()
        for ((id, binding) in bindings) {
            val (time, raw) = history[id]?.lastOrNull { it.first <= t } ?: continue
            binding.reading(raw, t - time)?.let { values[binding.axis] = it }
        }
        return MotionFrame(values, fixAgeUs)
    }
}

/** SimSession.fix supplies a synchronous wheel, RPM and throttle directly, outside the recorder reader. */
internal fun PassReading.syncedMotion(): MotionFrame? {
    if (motion != null || steerDeg == null) return motion
    val values = mutableMapOf(MotionAxis.WheelDeg to MotionReading(steerDeg, 0L, MotionSource.Wheel))
    throttlePct?.takeIf { it.isFinite() }?.let {
        values[MotionAxis.ThrottlePct] = MotionReading(it, 0L, MotionSource.Pedals)
    }
    rpm?.takeIf { it.isFinite() }?.let { values[MotionAxis.Rpm] = MotionReading(it, 0L, MotionSource.Transmission) }
    return MotionFrame(values)
}
