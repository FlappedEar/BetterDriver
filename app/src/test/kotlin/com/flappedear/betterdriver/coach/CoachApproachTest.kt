package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.live.Fix
import org.junit.Assert.assertEquals
import org.junit.Test

class CoachApproachTest {
    @Test
    fun theTrackMessagePreservesTheApproachAcrossTheProcessBoundary() {
        val fixes = List(251) { i -> Fix(i * 40_000L, 52.4 + i * 0.00001, 16.8) }
        assertEquals(fixes, CoachProtocol.unpack(CoachProtocol.pack(fixes)))
        assertEquals(emptyList<Fix>(), CoachProtocol.unpack(null))
    }
}
