package com.flappedear.betterdriver.analysis.real

import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.line.analyzeLine
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.coach.coachFixes
import com.flappedear.betterdriver.recorder.store.SessionStore
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Untouched RaceChrono recordings. These establish coverage and abstention, not slip ground truth. */
class DynamicsCorpusTest {
    @TempDir
    lateinit var tmp: File

    @Test
    fun `recorded track sessions keep their own channels and never inherit the FR-S calibration`() {
        val store = SessionStore(File(tmp, "sessions"))
        val days = listOf(
            RealCorpus.jastrzabTrack() to RealCorpus.JASTRZAB_DAY,
            RealCorpus.silesiaTrack() to RealCorpus.SILESIA_DAY,
        )
        for ((track, files) in days) {
            var windows = 0
            var hands = 0
            var events = 0
            for (file in files) {
                val id = RealCorpus.import(store, File(tmp, "staging"), file, listOf(track)).id
                val recorded = store.read(id)
                val session = telemetrySessionOf(recorded, track)
                assertNull(session.steeringModel)
                val fixes = recorded.coachFixes().toList()
                assertTrue(fixes.isNotEmpty())
                assertTrue(fixes.all { it.steeringModel == null })
                val line = analyzeLine(analyzeSession(session), session)
                val corners = line?.corners.orEmpty()
                windows += corners.size
                val wheel = corners.mapNotNull { it.reference.steering }
                hands += wheel.size
                assertTrue(wheel.all { it.pushDeg == null })
                if (fixes.none { it.steerDeg != null }) assertTrue(wheel.isEmpty())
                events += wheel.sumOf { it.observations.size }
            }
            assertTrue(windows > 0)
            println("DYNAMICS_CORPUS ${track.id} sessions=${files.size} windows=$windows wheel=$hands events=$events")
        }
    }
}
