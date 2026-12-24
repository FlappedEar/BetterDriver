package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.ChannelDef
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.timing.steering.MotionAxis
import com.flappedear.betterdriver.timing.steering.MotionFrame
import com.flappedear.betterdriver.timing.steering.MotionReading
import com.flappedear.betterdriver.timing.steering.MotionSource
import com.flappedear.betterdriver.timing.steering.motionBinding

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
    private val latest = mutableMapOf<Int, Pair<Long, Double>>()

    fun read(set: SampleSet) {
        for (v in set.values) {
            if (v.channelId in bindings) latest[v.channelId] = set.tMicros to v.value
        }
    }

    fun frame(t: Long): MotionFrame {
        val values = mutableMapOf<MotionAxis, MotionReading>()
        for ((id, binding) in bindings) {
            val (time, raw) = latest[id] ?: continue
            binding.reading(raw, t - time)?.let { values[binding.axis] = it }
        }
        return MotionFrame(values)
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
