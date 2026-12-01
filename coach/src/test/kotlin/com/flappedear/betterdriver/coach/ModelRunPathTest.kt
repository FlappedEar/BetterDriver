@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.coach.model.ModelTrack
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackLine
import com.flappedear.betterdriver.timing.venue.VenueStore
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The model line on the coach's own path (FBBD-514): from the fixes a recording hands the coach run
 * to the session's events, as both apps run it. A made-up venue and made-up laps.
 */
class ModelRunPathTest {
    @TempDir
    lateinit var tmp: File

    private val events = mutableListOf<Pair<String, String>>()
    private val posted = ArrayDeque<() -> Unit>()
    private var clock = 0L
    private val origin = ModelTrack.venue().origin
    private val track = Track(
        "model-test", "Model test", origin,
        startFinish = TrackLine(GeoPoint(origin.lat - 0.0001, origin.lon), GeoPoint(origin.lat + 0.0001, origin.lon)),
    )

    private object Silent : CoachVoiceOut {
        override val speaking = false

        override fun say(text: String, sound: CueSound) = true
    }

    private fun run(worker: (((() -> Unit)) -> Unit)?) = CoachRun(
        "s1", CoachSettings(Verbosity.Full), CoachFolders.under(File(tmp, "coach").path, File(tmp, "sessions").path),
        object : CoachReferenceSource {
            override fun reference(track: Track, exclude: String, plan: PlannedTargets?): CoachReference? = null

            override fun drivenSameDay(reference: CoachReference, nowUtcMillis: Long) = false
        },
        Silent, { clock }, { 0L }, { posted.addLast(it) }, { _, kind, text -> events += kind to text },
        background = worker,
    )

    private fun CoachRun.laps(count: Int) {
        var start = 0L
        repeat(count) {
            for (f in ModelTrack.drive(ModelTrack.centre(), start)) {
                clock = f.tMicros
                fix(CoachFix(f.tMicros, f.lat, f.lon, speedKmh = f.speedMps * 3.6))
                while (posted.isNotEmpty()) posted.removeFirst()()
            }
            start += ModelTrack.lapMicros(ModelTrack.centre())
        }
    }

    private fun model() = events.filter { it.first == CoachEvents.MODEL }.map { it.second }

    @Test
    fun `with a venue map the model line observes and records its decisions`() {
        VenueStore(File(tmp, "coach/venues").path).save(ModelTrack.venue())
        val run = run { it() }
        run.begin("live", "speaker")
        run.start(track)
        run.laps(3)
        val lines = model()
        assertTrue(lines.first().startsWith("layout=A>B>") && "mode=observe" in lines.first(), lines.joinToString("\n"))
        assertTrue(lines.any { it.startsWith("decision=none") && "reason=" in it }, lines.joinToString("\n"))
        // Nothing of it is said, and nothing failed.
        assertTrue(events.none { it.first == CoachEvents.PROBLEM }, events.joinToString("\n"))
    }

    @Test
    fun `without a venue map or a worker the coach runs as before`() {
        val none = run { it() }
        none.begin("live", "speaker")
        none.start(track)
        none.laps(2)
        assertTrue(model().isEmpty())
        // A venue map but no worker to do the sums on: off, never on the coach's own thread.
        VenueStore(File(tmp, "coach/venues").path).save(ModelTrack.venue())
        val unthreaded = run(null)
        unthreaded.begin("live", "speaker")
        unthreaded.start(track)
        unthreaded.laps(2)
        assertTrue(model().isEmpty())
    }
}
