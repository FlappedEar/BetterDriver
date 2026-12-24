@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.recorder.ChannelDef
import com.flappedear.betterdriver.recorder.ChannelValue
import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.ImportOrigin
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.recorder.SessionInfo
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.store.SessionState
import com.flappedear.betterdriver.timing.steering.SteeringModel
import kotlin.test.Test
import kotlin.test.assertEquals

/** FBBD-570. The very same steering channel can belong to a different car on the next drive. */
class SteeringSessionTest {
    private val wheel = ChannelDef(500, "obd_steering_angle", "deg", "CAN")
    private val channels = listOf(GnssChannels.LAT, GnssChannels.LON, wheel)
    private val points = listOf(
        ChannelValue(GnssChannels.LAT.id, 52.0),
        ChannelValue(GnssChannels.LON.id, 20.0),
        ChannelValue(wheel.id, 78.0),
    )

    @Test
    fun `coach replay and analysis resolve the same car for each recording`() {
        val known = SessionInfo(0L, car = "Scion FR-S", channels = channels)
        val sessions = listOf(
            known to SteeringModel.Frs,
            known.copy(car = "F4") to null,
            known.copy(car = "") to null,
            known.copy(imported = ImportOrigin("VBO", "sim.vbo")) to null,
            known to SteeringModel.Frs,
        )
        sessions.forEachIndexed { index, (info, expected) ->
            val recording = SessionData(
                "s$index", info, SessionState.FINISHED, channels.associateBy { it.id },
                listOf(SampleSet(10_000L, points)), emptyList(), null, 0L, 0L,
            )
            val fix = recording.coachFixes().single()
            val analysis = telemetrySessionOf(recording, startFinish = null)
            assertEquals(expected, fix.steeringModel)
            assertEquals(expected, analysis.steeringModel)
            assertEquals(78.0, fix.steerDeg)
            assertEquals(78.0, analysis.valueAt(wheel.name, 0.0))
        }
    }
}
