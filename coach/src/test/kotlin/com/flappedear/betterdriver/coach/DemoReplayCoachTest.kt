@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.GnssChannels
import com.flappedear.betterdriver.recorder.SampleSet
import com.flappedear.betterdriver.timing.demo.SessionReplay
import com.flappedear.betterdriver.timing.live.toFix
import com.flappedear.betterdriver.timing.track.TrackJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The coach on the Silesia Ring replay built into the app (FBBD-237), as Arek drove it on the Demo
 * track on 19 Oct 2026 at Full: Arek's real laps, some out of the pit lane, some lifted off for
 * traffic or to cool down. Laps 6 and 13 start out of the pit lane at 16 and 49 km/h; laps 10 and
 * 16 lift off from race pace just past the line.
 */
class DemoReplayCoachTest {
    private val updates: List<CoachUpdate> by lazy {
        val dir = File("../app/src/main/assets/demo")
        val track = TrackJson.decode(File(dir, "silesia-ring.track.json").readText())
        val replay = SessionReplay.read(File(dir, "silesia-ring.replay").readText(), 0L)
        val engine = CueEngine(track, CoachSettings(verbosity = Verbosity.Full, audioDelayMillis = 120))
        (0L until Minutes * 60 * replay.rateHz).mapNotNull { n ->
            val t = n * 1_000_000L / replay.rateHz
            val values = replay.fix(n)
            val fix = SampleSet(t, values).toFix() ?: return@mapNotNull null
            val kmh = values.firstOrNull { it.channelId == GnssChannels.SPEED_KMH.id }?.value
            engine.update(CoachFix(t, fix.lat, fix.lon, kmh))
        }
    }

    private val cues: List<Cue> get() = updates.flatMap { it.cues }

    private val engineResults: List<CueResult> get() = updates.flatMap { it.results }

    private val corner get() = cues.filter { it.kind == CueKind.Corner }

    @Test
    fun `getting up to speed out of the pit lane is not cooling down`() {
        assertTrue(corner.any { it.lap == 6 }, "lap 6 is coached: ${corner.map { it.lap }}")
    }

    @Test
    fun `no advice is measured against a lap driven cooling down`() {
        val from = corner.mapNotNull { it.before?.lap }
        assertTrue(from.none { it == 10 || it == 16 }, "advice from laps $from")
    }

    @Test
    fun `no praise for a corner driven cooling down`() {
        val praised = cues.filter { it.kind == CueKind.Praise }.mapNotNull { it.praised?.lap }
        assertTrue(praised.none { it == 10 || it == 16 }, "praise for laps $praised")
    }

    @Test
    fun `no lap time is said for a lap out of the pit lane - FBBD-520`() {
        val times = cues.filter { it.kind == CueKind.LapTime }.map { it.lap }
        assertTrue(6 !in times && 13 !in times, "lap times said for laps $times")
    }

    @Test
    fun `no cue result is measured on the way out of the pit lane - FBBD-520`() {
        // Lap 6 drives Turn 1 out of the pit lane at 86 km/h, where race pace is 145.
        val corner1 = engineResults.filter { it.after.lap == 6 && it.after.corner == 1 }
        assertTrue(corner1.isEmpty(), "results $corner1")
    }

    @Test
    fun `a lap time is said when the next lap is lifted off`() {
        val times = cues.filter { it.kind == CueKind.LapTime }.map { it.lap }
        assertTrue(9 in times && 16 in times, "lap times said for laps $times")
    }

    @Test
    fun `best yet at most once per corner in each stint`() {
        // Stints start out of the pit lane on laps 6 and 13 (FBBD-504).
        val bestYet = cues.filter { it.praise == Praise.BestYet }
            .map { (if (it.lap < 6) 0 else if (it.lap < 13) 1 else 2) to it.corner }
        assertTrue(bestYet.size == bestYet.toSet().size, "best yet (stint, corner): $bestYet")
    }

    @Test
    fun `a lap time is a new best or the gap to it`() {
        val times = cues.filter { it.kind == CueKind.LapTime }.map { it.text }
        val form = Regex("""Best lap, .+|level with best|plus \d+ (tenths?|seconds?)(, losing in Turn \d+)?""")
        assertTrue(times.all { form.matches(it) }, "lap times: $times")
        // Lap 8 lost 9.9 s in a near stop at Turn 4 (a pass too weak to coach from): no other corner
        // is named for its 13 s (FBBD-527; it said "losing in Turn 5", 2.2 s, before).
        val lap8 = cues.single { it.kind == CueKind.LapTime && it.lap == 8 }.text
        assertEquals("plus 13 seconds", lap8, "lap times: $times")
    }

    private companion object {
        const val Minutes = 42L
    }
}
