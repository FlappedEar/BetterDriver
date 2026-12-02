@file:Suppress("MagicNumber") // Hand-made pools and the limits read from them.

package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CapabilityEnvelopeTest {
    private fun pool(vararg levels: Double) = AxisPool.of(levels.mapIndexed { i, g -> PoolObservation(g, 1000L * i) })

    @Test
    fun theLimitIsTheLevelReachedTwice() {
        val envelope = envelopeOf(listOf(BandPool(4, brake = pool(0.7, 1.4, 0.98, 1.0, 0.95, 0.9))), AxisPool())
        val band = envelope.bands.single()
        assertEquals(90.0, band.speedKmh)
        // 1.4 g once is a kerb or a fault; 1.0 g was reached twice. Of the top five the middle one lies 0.03 g
        // from their median, 0.98: a spread of 0.044 g, whatever the 1.4 says.
        assertEquals(GgvLimit(1.0, LimitBasis.Demonstrated, 6, 0.044), band.brake)
        assertEquals(GgvLimit(0.0, LimitBasis.Unknown), band.left)
        assertEquals(UndemonstratedBlend, envelope.blend)
    }

    @Test
    fun withManyManoeuvresTheLimitIsTheOneATwentiethReach() {
        // A hundred manoeuvres from 0.01 to 1.00 g: the fifth highest. The eleven around it lie 0.044 g apart.
        val many = pool(*DoubleArray(100) { (it + 1) / 100.0 })
        val brake = envelopeOf(listOf(BandPool(4, brake = many)), AxisPool()).bands.single().brake
        assertEquals(GgvLimit(0.96, LimitBasis.Demonstrated, 100, 0.044), brake)
        // Banking cannot be measured: it is in every lateral spread, on top of how the manoeuvres agree.
        val left = envelopeOf(listOf(BandPool(4, left = many)), AxisPool()).bands.single().left
        assertEquals(0.96, left.g)
        assertEquals(hypot(0.0445, BankingSpreadG), left.spreadG, 0.001)
        val agreed = envelopeOf(listOf(BandPool(4, right = pool(0.9, 0.9, 0.9))), AxisPool()).bands.single().right
        assertEquals(hypot(MeasurementSpreadG, BankingSpreadG), agreed.spreadG, 0.001)
        assertEquals(KeptManoeuvres, many.top.size)
    }

    @Test
    fun aBandWithoutTwoManoeuvresBorrowsFromItsNeighbourAndTheDriveOnlyFromAFasterOne() {
        val shown = pool(0.5, 0.5, 0.5)
        val envelope = envelopeOf(
            listOf(
                BandPool(2, right = pool(0.8, 0.8)),
                BandPool(4, brake = shown, drive = shown),
                BandPool(5, brake = pool(0.9)),
                BandPool(7, right = pool(0.6)),
            ),
            AxisPool(),
        )
        assertEquals(listOf(50.0, 70.0, 90.0, 110.0, 130.0, 150.0), envelope.bands.map { it.speedKmh })
        val brake = envelope.bands.map { it.brake }
        // Its own once-seen 0.9 g does not count against the neighbour's 0.5 g seen three times.
        assertEquals(GgvLimit(0.5, LimitBasis.Demonstrated, 3, 0.03), brake[2])
        assertEquals(GgvLimit(0.5, LimitBasis.Assumed, 1, 0.06), brake[3])
        assertEquals(GgvLimit(0.5, LimitBasis.Assumed, 0, 0.09), brake[0])
        assertEquals(GgvLimit(0.5, LimitBasis.Assumed, 0, 0.12), brake[5])
        // The drive falls with speed: a slower band may take it from a faster one, never the other way.
        val drive = envelope.bands.map { it.drive }
        assertEquals(GgvLimit(0.5, LimitBasis.Assumed, 0, 0.09), drive[0])
        assertEquals(GgvLimit(0.5, LimitBasis.Demonstrated, 3, 0.03), drive[2])
        for (faster in 3..5) assertEquals(LimitBasis.Unknown, drive[faster].basis)
        // Nothing was seen of the left. Of the right: 0.8 g twice at 50 km/h, lent to every band, ever less sure.
        assertEquals(LimitBasis.Unknown, envelope.bands[3].left.basis)
        assertEquals(GgvLimit(0.8, LimitBasis.Assumed, 1, 0.192), envelope.bands[5].right)
        assertNull(demonstrated(envelope, 150 / 3.6, Axis.Right))
        assertEquals(0.8, demonstrated(envelope, 50 / 3.6, Axis.Right))
        assertEquals(0.8, envelope.highest(Axis.Right)!!.g)
    }

    @Test
    fun aLimitSeenOnceIsAssumedWithAWideSpreadAndLentWider() {
        val envelope = envelopeOf(listOf(BandPool(3, left = pool(0.7)), BandPool(5, brake = pool(0.9))), AxisPool())
        assertEquals(GgvLimit(0.7, LimitBasis.Assumed, 1, OnceSeenSpreadG), envelope.bands[0].left)
        assertEquals(GgvLimit(0.7, LimitBasis.Assumed, 0, 0.16), envelope.bands[2].left)
        assertEquals(GgvLimit(0.9, LimitBasis.Assumed, 0, 0.13), envelope.bands[1].brake)
    }

    @Test
    fun theBlendIsTheExponentReachedTwice() {
        val pools = listOf(BandPool(4, brake = pool(1.0, 1.0)))
        assertEquals(1.0, envelopeOf(pools, pool(2.4)).blend)
        assertEquals(1.9, envelopeOf(pools, pool(2.4, 1.9, 1.2)).blend)
        assertEquals(MaxBlend, envelopeOf(pools, pool(9.0, 7.0)).blend)
    }
}
