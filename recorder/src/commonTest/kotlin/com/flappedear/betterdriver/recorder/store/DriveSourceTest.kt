package com.flappedear.betterdriver.recorder.store

import com.flappedear.betterdriver.recorder.DriveSource
import com.flappedear.betterdriver.recorder.ImportOrigin
import com.flappedear.betterdriver.recorder.Provenance
import com.flappedear.betterdriver.recorder.SessionInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriveSourceTest {
    private val car = SessionInfo(0, car = "FR-S", carId = "stock")

    @Test
    fun unknownOrMissingEvidencePreservesTheImportWithoutTrustingIt() {
        val origin = ImportOrigin("VBO", "old.vbo", "RaceChrono", source = DriveSource.REAL)
        val info = car.copy(imported = origin)
        val entries = metaEntries("drive", info)
        assertEquals(info, metaFromEntries(entries))
        for (old in listOf(entries - "imported.source", entries + ("imported.source" to "FUTURE"))) {
            val read = metaFromEntries(old)
            assertEquals(origin.copy(source = DriveSource.UNKNOWN), read.imported)
            assertFalse(car.sharesReferenceWith(read))
        }
    }

    @Test
    fun onlyARealDriveWithTheSameProfileCanContribute() {
        val demo = car.copy(devices = listOf(Provenance.DemoDevice))
        assertEquals(DriveSource.DEMO, metaFromEntries(metaEntries("demo", demo)).driveSource)
        assertFalse(car.sharesReferenceWith(demo))
        assertTrue(car.sharesReferenceWith(car.copy(car = "Renamed")))
        assertFalse(car.sharesReferenceWith(car.copy(carId = "track")))
        assertFalse(car.sharesReferenceWith(SessionInfo(0)))
        assertFalse(car.copy(carId = null).eligibleForReference)
    }
}
