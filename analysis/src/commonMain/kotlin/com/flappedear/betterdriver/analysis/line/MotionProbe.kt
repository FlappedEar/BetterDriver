package com.flappedear.betterdriver.analysis.line

import com.flappedear.betterdriver.analysis.data.Aliases
import com.flappedear.betterdriver.analysis.data.TelemetryChannel
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.timing.steering.MotionAxis
import com.flappedear.betterdriver.timing.steering.MotionFrame
import com.flappedear.betterdriver.timing.steering.MotionReading
import com.flappedear.betterdriver.timing.steering.motionBinding
import kotlin.math.roundToLong

private const val SecondUs = 1_000_000.0

/** Use the actual preceding sample at each station. Interpolation would invent wheel and pedal packets. */
internal class MotionProbe(session: TelemetrySession, wheel: TelemetryChannel?) {
    private val channels = session.channels.values.mapNotNull { c ->
        val binding = motionBinding(c.name, c.unit, c.provenance) ?: return@mapNotNull null
        val selected = when (binding.axis) {
            MotionAxis.WheelDeg -> c === wheel
            MotionAxis.ThrottlePct -> c === session.channel(Aliases.THROTTLE)
            else -> true
        }
        (c to binding).takeIf { selected }
    }

    fun at(seconds: Double): MotionFrame? {
        if (channels.isEmpty()) return null
        val samples = mutableMapOf<MotionAxis, MotionReading>()
        for ((channel, binding) in channels) {
            val hit = channel.timestamps.binarySearch(seconds)
            val index = if (hit < 0) -hit - 2 else hit
            if (index < 0) continue
            val age = (seconds * SecondUs).roundToLong() - (channel.timestamps[index] * SecondUs).roundToLong()
            binding.reading(channel.values[index], age)?.let { samples[binding.axis] = it }
        }
        return MotionFrame(samples)
    }
}
