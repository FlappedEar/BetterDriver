@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.recording

import com.flappedear.betterdriver.feature.track.NoTileValue
import com.flappedear.betterdriver.recorder.PhoneFix
import com.flappedear.betterdriver.recorder.live.LiveTracker
import com.flappedear.betterdriver.recorder.phoneFixSet
import com.flappedear.betterdriver.setup.TileIds
import org.junit.Assert.assertEquals
import org.junit.Test

class GnssTilesTest {
    @Test
    fun aPositionAloneCannotKeepSpeedOrSatellitesOnScreen() {
        var now = 0L
        val tracker = LiveTracker("drive", 0, { now })
        fun step(speed: Double?, satellites: Int?, expectedSpeed: String, expectedSats: String) {
            val fix = PhoneFix(52.4, 16.8, now / 1_000, speedMs = speed, satellites = satellites)
            tracker.onSamples(phoneFixSet(now, fix))
            val live = tracker.snapshot()
            fun tile(id: String) = trackTile(id, TileSources(live, null, false))!!.value
            assertEquals(expectedSpeed, tile(TileIds.SPEED))
            assertEquals(expectedSats, tile(TileIds.SATELLITES))
            now += 4_000_000
        }
        step(null, 10, NoTileValue, "10")
        step(25.0, 10, "90", "10")
        step(null, 11, NoTileValue, "11")
        step(10.0, null, "36", NoTileValue)
        step(0.0, 12, "0", "12")
    }
}
