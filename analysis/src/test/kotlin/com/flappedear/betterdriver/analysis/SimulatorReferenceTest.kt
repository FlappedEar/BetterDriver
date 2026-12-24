@file:Suppress("MagicNumber", "LongMethod")

package com.flappedear.betterdriver.analysis

import com.flappedear.betterdriver.analysis.line.LinePlan
import com.flappedear.betterdriver.analysis.line.LinePlanStore
import com.flappedear.betterdriver.coach.CoachLibrary
import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.Provenance
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.recorder.vbo.VboColumn
import com.flappedear.betterdriver.recorder.vbo.VboDocument
import com.flappedear.betterdriver.recorder.vbo.VboWriter
import com.flappedear.betterdriver.timing.circuits.CircuitList
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackLine
import com.flappedear.betterdriver.transfer.foreign.SessionImport
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Synthetic VBOs following the VBD exports in the audit of 48ad0a5b (FBBD-547). */
class SimulatorReferenceTest {
    @Test
    fun coachSkipsLegacyPlansAndOtherProfilesButPreservesHistory(@TempDir dir: File) {
        val track = Track("layout", "Layout", GeoPoint(52.4, 16.8), layout = "Short")
        val store = LinePlanStore(dir.path)
        val drive = LinePlan(
            trackId = track.id, sessionId = "drive", sessionStartUtcMillis = 1,
            referenceLapNumber = 1, referenceLapSeconds = 120.0, laps = 1, sessions = 1, corners = emptyList(),
        ).at(track)
        val other = drive.copy(sessionId = "other", sessionStartUtcMillis = 2)
        val legacy = drive.copy(
            sessionId = "legacy", sessionStartUtcMillis = 3, trackRevision = null, trackLayout = null,
        )
        listOf(drive, other, legacy).forEach { store.save(it) }

        val ids = setOf("drive", "legacy")
        assertEquals(legacy, store.get(track.id))
        assertEquals(drive, store.forCoach(track, ids))
        assertEquals(other, store.forCoach(track, setOf("other")))
        assertNull(store.forCoach(track.copy(revision = track.revision + 1), ids))
        assertNull(store.forCoach(track.copy(layout = "Long"), ids))
        assertNull(store.forCoach(track, setOf("legacy")))
    }

    private data class ImportResult(
        val inReference: Boolean,
        val sats: Provenance?,
        val receiver: String?,
        val channels: List<String>,
    )

    // Same columns and comments as VboFile, LiveVbo and SessionExport in VBD 194283d.
    private fun importLap(
        sim: String? = null,
        live: Boolean = false,
        saved: Boolean = false,
        disclaimer: Boolean = true,
    ): ImportResult {
        val root = Files.createTempDirectory("betterdriver-audit-").toFile()
        try {
            val center = GeoPoint(52.4, 16.8)
            val frame = LocalFrame(center)
            val line = TrackLine.across(frame.toGeo(Xy(0.0, -180.0)), 90.0)
            val track = Track("layout", "Layout", center, startFinish = line)
            val epoch = 1_796_200_000_000L
            fun extra(name: String, unit: String, digits: Int) =
                VboColumn(name, name, unit.ifEmpty { "-" }, VboWriter.decimal(if (live) digits else 3))
            val columns = listOf(
                VboColumn("satellites", "sats", "", VboWriter::sats),
                VboColumn("time", "time", "", VboWriter::time),
                VboColumn("latitude", "lat", "", VboWriter::latitude),
                VboColumn("longitude", "long", "", VboWriter::longitude),
                VboColumn("velocity kmh", "velocity", "", VboWriter::velocity),
                VboColumn("heading", "heading", "", VboWriter::heading),
            ) + listOfNotNull(
                if (!live) VboColumn("height", "height", "", VboWriter::height) else null,
                extra("throttle", "%", 1), extra("brake", "%", 1), extra("steering_angle", "deg", 2),
                extra("rpm", "rpm", 0), extra("gear", "", 0), extra("lap_dist", "m", 3),
                extra("lap", "", 0), extra("on_pit_road", "", 0),
            ) + if (live) listOf(
                extra("session_time", "s", 4), extra("yaw", "rad", 6), extra("velocity_x", "m/s", 4),
                extra("velocity_y", "m/s", 4), extra("speed", "m/s", 4), extra("on_track", "", 0),
                extra("long_accel", "m/s2", 4), extra("lat_accel", "m/s2", 4),
            ) else emptyList()
            val warning = "Satellites: 12 in every row, not measured (simulator, no GPS)"
            val comments = if (sim != null) {
                listOf(sim, warning, "Layout - Full", "Car") + if (live) listOfNotNull(
                    "TrackName: layout", "TrackDisplayName: Layout", "TrackConfigName: Full",
                    "DriverCarIdx: 0", "CarIdx: 0", "CarScreenName: Car",
                    if (sim == "Assetto Corsa") "VbdSim: ac" else null,
                ) else emptyList()
            } else {
                listOf("Generated by Racelogic")
            }
            val rows = sequence {
                var a = -0.3
                var i = 0
                while (a < 10 * PI + 0.3) {
                    val point = frame.toGeo(Xy(180.0 * sin(a), -180.0 * cos(a)))
                    val v = 30.0 + 8.0 * cos(4 * a)
                    val base = doubleArrayOf(12.0, epoch + 50.0 * i, point.lat, point.lon, v * 3.6, 90 - a * 180 / PI)
                    val angle = (a + 2 * PI) % (2 * PI)
                    val inputs = doubleArrayOf(
                        50.0, 0.0, 12.0, 4000.0, 3.0, 180.0 * angle,
                        kotlin.math.floor(a / (2 * PI)) + if (sim == "Assetto Corsa") 1.0 else 2.0, 0.0,
                    )
                    val raw = doubleArrayOf(i * 0.05, a, v, 0.0, v, 1.0, 0.0, v * v / 180.0)
                    yield(if (live) base + inputs + raw else base + 0.0 + inputs)
                    a += v * 0.05 / 180.0
                    i++
                }
            }
            val text = StringBuilder()
            VboWriter(text).write(VboDocument(epoch, columns, comments, rows = rows))
            if (saved) {
                // SessionExport adds this disclaimer to the shared export.
                val source = SessionStore(File(root, "source"))
                val kept = SessionImport(source, File(root, "temp")).import(
                    text.toString().byteInputStream(), "test.vbo", listOf(track), CircuitList.Empty,
                )
                val data = source.read(source.dir(kept.id), samples = true)
                val out = java.io.ByteArrayOutputStream()
                com.flappedear.betterdriver.recorder.vbo.VboExporter.export(
                    data, out, derived = com.flappedear.betterdriver.analysis.recorded.vboAccelerationsOrNone(data),
                )
                text.clear()
                val exported = out.toString("UTF-8")
                check("BetterDriver source: SIMULATOR" in exported)
                val header = "[comments]\r\n"
                text.append(if (disclaimer) exported.replace(header, "$header$warning\r\n") else exported)
            }
            val store = SessionStore(File(root, "sessions"))
            val result = SessionImport(store, File(root, "stage")).import(
                text.toString().byteInputStream(), "test.vbo", listOf(track), CircuitList.Empty,
            )
            val ref = CoachLibrary(store, File(root, "coach")) { listOf(track) }.reference(track)
            val sats = result.info.channels.firstOrNull { it.id == GnssChannels.SATS.id }?.provenance
            return ImportResult(
                ref?.sessions?.contains(result.id) == true, sats, result.info.imported?.receiver,
                result.info.channels.map { it.name },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    private fun expectSimulation(result: ImportResult) {
        check(!result.inReference && result.sats == Provenance.SIMULATED) { result }
    }

    @Test
    fun mobileReexportRetainsSourceWithoutTheVbdDisclaimer() =
        expectSimulation(importLap("iRacing", saved = true, disclaimer = false))

    @Test fun assettoCorsaVbo() = expectSimulation(importLap("Assetto Corsa"))
    @Test fun iRacingVbo() = expectSimulation(importLap("iRacing"))
    @Test fun assettoCorsaLiveVbo() = expectSimulation(importLap("Assetto Corsa", live = true))
    @Test fun iRacingLiveVbo() = expectSimulation(importLap("iRacing", live = true))
    @Test fun assettoCorsaSavedVbo() = expectSimulation(importLap("Assetto Corsa", saved = true))
    @Test fun iRacingSavedVbo() = expectSimulation(importLap("iRacing", saved = true))

    @Test
    fun controlOrdinaryVboCanBuildAReference() {
        val normal = importLap()
        check(normal.inReference && normal.sats == Provenance.MEASURED_GNSS_RECEIVER) { normal }
    }
}
