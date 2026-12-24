package com.flappedear.betterdriver.recorder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The phone-GPS stamping both apps use (FBBD-275, FBBD-332). */
class PhoneGnssTest {
    @Test
    fun aFixIsStampedWhenItWasMeasured() {
        assertEquals(59_700_000L, phoneFixMicrosByAge(60_000_000L, 300_000L))
    }

    @Test
    fun cachedPreStartAndUnsynchronisedFixesHaveNoRecordingTime() {
        val boot = 900_000_000_000L
        assertNull(phoneFixMicros(250_000L, boot, boot - 5_000_000_000L))
        assertNull(phoneFixMicrosByAge(250_000L, 5_000_000L))
        assertNull(phoneFixMicrosByAge(250_000L, 300_000L))
        assertNull(phoneFixMicrosByAge(60_000_000L, 2_000_001L))
        assertNull(phoneFixMicrosByAge(60_000_000L, -1L))
        assertNull(phoneFixMicros(60_000_000L, boot, boot + 1L))
        assertEquals(0L, phoneFixMicrosByAge(250_000L, 250_000L))
        assertEquals(58_000_000L, phoneFixMicrosByAge(60_000_000L, 2_000_000L))
    }

    @Test
    fun deliveryAgeAndQualitySurviveInTheRecordedSet() {
        val fix = PhoneFix(50.1, 14.4, 1_790_000_000_000, accuracyM = 3.5)
        val set = measuredPhoneFix(59_700_000, 60_000_000, fix)
        val values = set.values.associate { it.channelId to it.value }
        assertEquals(300.0, values[PhoneGnssChannels.AGE.id])
        assertEquals(3.5, values[PhoneGnssChannels.ACCURACY.id])
        assertEquals(fix.utcMillis.toDouble(), values[GnssChannels.UTC_MS.id])
    }

    @Test
    fun aSetHoldsOnlyWhatThePhoneGave() {
        val set = phoneFixSet(0L, PhoneFix(lat = 50.1, lon = 14.4, utcMillis = 1L, speedMs = 10.0))
        val ids = set.values.map { it.channelId }
        val expected = listOf(GnssChannels.UTC_MS, GnssChannels.LAT, GnssChannels.LON, GnssChannels.SPEED_KMH)
        assertEquals(expected.map { it.id }, ids)
        assertEquals(36.0, set.values.last().value, 1e-9)
    }
}
