@file:Suppress("MagicNumber") // Columns, sizes and bounds of the corpus files.

package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.analysis.capability.Conditions
import com.flappedear.betterdriver.analysis.weather.Surface
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.venue.EdgeBasis
import com.flappedear.betterdriver.timing.venue.VenueCorridor
import com.flappedear.betterdriver.timing.venue.VenueNode
import com.flappedear.betterdriver.timing.venue.VenuePackage
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The model line on Arek's real recordings (FBBD-517): the corpus of `analysis/src/test/resources/real`,
 * each session replayed fix by fix through [ModelCoach] as the app runs it, observing.
 *
 * What is measured: whether and when the layout is recognised, the model's error on passes it has
 * not seen, what it would have asked for and why not, and how long a lap's sums take.
 *
 * What is NOT measured: the advice itself. No aerial image of either circuit is in the repository,
 * so the track's edges here are the widest the car drove in the day's first session, which is the
 * very edge source the model line must not use in the app. A change found here stays inside what
 * was driven and says nothing about road the car never used.
 */
class ModelLineRealTest {
    private class Fix(val tMicros: Long, val lat: Double, val lon: Double, val speedMps: Double)

    private fun read(name: String): List<Fix> {
        val file = File("../analysis/src/test/resources/real/$name")
        val lines = GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }.lines()
        val header = lines.dropWhile { it.trim() != "[header]" }.drop(1).takeWhile { it.isNotBlank() }
        fun column(title: String) = header.indexOfFirst { it.trim() == title }.also { check(it >= 0) { title } }
        val time = column("time")
        val lat = column("latitude")
        val lon = column("longitude")
        val speed = column("velocity kmh")
        return lines.dropWhile { it.trim() != "[data]" }.drop(1).filter { it.isNotBlank() }.map { row ->
            val c = row.trim().split(Regex("\\s+"))
            val hms = c[time].toDouble()
            val seconds = (hms / 10000).toInt() * 3600 + (hms / 100).toInt() % 100 * 60 + hms % 100
            // VBO: minutes, longitude positive to the west.
            Fix((seconds * 1e6).toLong(), c[lat].toDouble() / 60, -c[lon].toDouble() / 60, c[speed].toDouble() / 3.6)
        }
    }

    /** The laps of [fixes] as index ranges, cut where the car passes its fastest point the same way. */
    private fun laps(fixes: List<Fix>, frame: LocalFrame): List<IntRange> {
        val p = fixes.map { frame.toXy(it.lat, it.lon) }
        val a = fixes.indices.maxBy { fixes[it].speedMps }.coerceIn(1, fixes.size - 2)
        val hx = p[a + 1].x - p[a - 1].x
        val hy = p[a + 1].y - p[a - 1].y
        val h = hypot(hx, hy)
        fun along(i: Int) = ((p[i].x - p[a].x) * hx + (p[i].y - p[a].y) * hy) / h
        fun across(i: Int) = ((p[i].y - p[a].y) * hx - (p[i].x - p[a].x) * hy) / h
        val cuts = mutableListOf<Int>()
        for (i in 1 until fixes.size) {
            val crosses = along(i - 1) < 0 && along(i) >= 0 && along(i) < 10 && kotlin.math.abs(across(i)) < 20
            val apart = cuts.isEmpty() || fixes[i].tMicros - fixes[cuts.last()].tMicros > 20_000_000
            if (crosses && apart) cuts += i
        }
        return cuts.zipWithNext { from, to -> from until to }
    }

    /**
     * A venue from the day's first session: the centre line is its fastest lap, the edges [Beyond]
     * outside the widest the car's middle was to either side of it on any lap (half a car and a
     * kerb), and never nearer than [MinHalfWidth]. An assumption standing in for the image.
     */
    private fun venue(id: String, fixes: List<Fix>): VenuePackage {
        val origin = GeoPoint(fixes[0].lat, fixes[0].lon)
        val frame = LocalFrame(origin)
        val laps = laps(fixes, frame)
        val durations = laps.map { fixes[it.last].tMicros - fixes[it.first].tMicros }.sorted()
        // Laps within a tenth of the middle one: no outlap, no stop.
        val middle = durations[durations.size / 2]
        val flying = laps.filter { fixes[it.last].tMicros - fixes[it.first].tMicros < middle * 1.1 }
        val fastest = flying.minBy { fixes[it.last].tMicros - fixes[it.first].tMicros }
        val raw = fastest.map { frame.toXy(fixes[it].lat, fixes[it].lon) }
        val n = raw.size
        fun smooth(of: (Xy) -> Double) = List(n) { i -> (-2..2).sumOf { of(raw[(i + it + n) % n]) } / 5 }
        val x = smooth { it.x }
        val y = smooth { it.y }
        val left = DoubleArray(n) { MinHalfWidth - Beyond }
        val right = DoubleArray(n) { MinHalfWidth - Beyond }
        for (lap in flying) for (k in lap) {
            val q = frame.toXy(fixes[k].lat, fixes[k].lon)
            val i = (0 until n).minBy { hypot(x[it] - q.x, y[it] - q.y) }
            val j = (i + 1) % n
            val d = hypot(x[j] - x[i], y[j] - y[i])
            val off = ((q.y - y[i]) * (x[j] - x[i]) - (q.x - x[i]) * (y[j] - y[i])) / d
            if (off > left[i]) left[i] = off
            if (-off > right[i]) right[i] = -off
        }
        // An edge does not jump from fix to fix: the widest of five stations.
        fun wide(of: DoubleArray) = List(n) { i -> (-2..2).maxOf { of[(i + it + n) % n] } + Beyond }
        val l = wide(left)
        val r = wide(right)
        val mid = n / 2
        fun corridor(cid: String, from: String, to: String, at: List<Int>) = VenueCorridor(
            cid, from, to, at.map { x[it] }, at.map { y[it] }, at.map { l[it] }, at.map { r[it] },
            EdgeBasis.Driven, accuracyMeters = 1.0,
        )
        return VenuePackage(
            id = id, name = id, origin = origin,
            nodes = listOf(VenueNode("N1", x[0], y[0]), VenueNode("N2", x[mid], y[mid])),
            corridors = listOf(
                corridor("A", "N1", "N2", (0..mid).toList()),
                corridor("B", "N2", "N1", (mid until n).toList() + 0),
            ),
        )
    }

    /** What one session's replay showed. */
    private class Seen(
        val name: String,
        val events: List<ModelEvent>,
        val jobMillis: List<Long>,
        val firstMicros: Long,
    ) {
        fun of(prefix: String) = events.filter { it.text.startsWith(prefix) }
        fun field(text: String, key: String) = Regex("(?<![a-z_])$key=(\\S+)").find(text)?.groupValues?.get(1)
    }

    private companion object {
        const val Beyond = 1.5
        const val MinHalfWidth = 5.0
    }

    private val progress = File(System.getProperty("java.io.tmpdir"), "model-line-real-progress.txt")

    private fun replay(name: String, venue: VenuePackage, fixes: List<Fix>): Seen {
        val options = ModelOptions()
        val car = SessionCar(name, 0L) { Conditions(Surface.Dry) }
        val events = mutableListOf<ModelEvent>()
        val millis = mutableListOf<Long>()
        lateinit var coach: ModelCoach
        coach = ModelCoach(venue, options, speak = false) { job ->
            val from = System.nanoTime()
            val answer = runModelJob(job, car, options)
            millis += (System.nanoTime() - from) / 1_000_000
            progress.appendText("$name lap ${job.lap} ${millis.last()} ms ${answer.reason}\n")
            coach.deliver(answer)
        }
        events += coach.conditions("dry", fixes[0].tMicros)
        progress.appendText("$name ${fixes.size} fixes\n")
        for (f in fixes) events += coach.fix(f.tMicros, f.lat, f.lon, f.speedMps).events
        return Seen(name, events, millis, fixes[0].tMicros)
    }

    private fun report(seen: Seen): String = buildString {
        val layouts = seen.of("layout=")
        val decided = layouts.firstOrNull()?.let { (it.tMicros - seen.firstMicros) / 1_000_000 }
        appendLine("== ${seen.name}")
        appendLine("layout: ${layouts.map { seen.field(it.text, "layout") }} first after ${decided}s")
        for (e in seen.of("restart") + seen.of("invalidated") + seen.of("held")) {
            appendLine("  ${(e.tMicros - seen.firstMicros) / 1_000_000}s ${e.text.take(120)}")
        }
        val none = seen.of("decision=none").groupingBy { seen.field(it.text, "reason") }.eachCount()
        appendLine("laps worked ${seen.jobMillis.size}; tasks ${seen.of("decision=task").size}; none $none")
        val results = seen.of("result ")
        appendLine("results ${results.groupingBy { seen.field(it.text, "outcome") }.eachCount()}")
        for (r in results) appendLine("  ${r.text.take(220)}")
        for (t in seen.of("decision=task")) appendLine("  ${t.text.take(260)}")
        val studies = seen.of("study ")
        val spreads = studies.mapNotNull { seen.field(it.text, "err_s")?.split("/") }
            .filter { it.size == 2 && it[1] != "na" }
        if (spreads.isNotEmpty()) {
            val bias = spreads.map { it[0].toDouble() }.sorted()
            val spread = spreads.map { it[1].toDouble() }.sorted()
            appendLine("model error over ${spreads.size} studies: bias median ${bias[bias.size / 2]} s " +
                "(min ${bias.first()}, max ${bias.last()}); " +
                "spread median ${spread[spread.size / 2]} s, max ${spread.last()} s")
        }
        val shares = studies.mapNotNull { seen.field(it.text, "share")?.toDoubleOrNull() }.sorted()
        if (shares.isNotEmpty()) appendLine("driver share of shown limits: median ${shares[shares.size / 2]}")
        studies.lastOrNull()?.let { last ->
            val lap = seen.field(last.text, "lap")
            for (s in studies.filter { seen.field(it.text, "lap") == lap }) appendLine("  ${s.text.take(240)}")
        }
        val ms = seen.jobMillis.sorted()
        if (ms.isNotEmpty()) appendLine("sums per lap: median ${ms[ms.size / 2]} ms, max ${ms.last()} ms (this JVM)")
        for (other in listOf("late", "stale", "skipped", "held")) {
            seen.of(other).takeIf { it.isNotEmpty() }?.let { appendLine("$other: ${it.size}") }
        }
    }

    private fun day(id: String, files: List<String>) {
        // One session of a day in every test run; the whole day with MODEL_REAL_SESSIONS=9 (minutes of sums).
        val most = System.getenv("MODEL_REAL_SESSIONS")?.toIntOrNull() ?: 1
        val sessions = files.take(most).map { it to read(it) }
        val venue = venue(id, sessions[0].second)
        val stations = venue.corridors.sumOf { it.xs.size }
        val out = StringBuilder("venue $id: $stations stations, geometry ${venue.geometryVersion}\n")
        val seen = sessions.map { (name, fixes) -> replay(name, venue, fixes) }
        seen.forEach { out.append(report(it)) }
        println(out)
        File(System.getProperty("java.io.tmpdir"), "model-line-real-$id.txt").writeText(out.toString())
        for (s in seen) {
            val layouts = s.of("layout=").mapNotNull { s.field(it.text, "layout") }.toSet()
            assertEquals(setOf("A>B>"), layouts, "${s.name}: one layout, driven forwards")
            assertTrue(s.jobMillis.isNotEmpty(), "${s.name}: laps were worked on")
            assertTrue(max(0, s.of("late").size) == 0, "${s.name}: no answer came late in replay")
        }
    }

    @Test
    fun jastrzab() = day(
        "jastrzab",
        listOf("1000", "1129", "1303", "1437", "1606", "1720").map { "jastrzab-2026-08-29-$it-racechrono.vbo.gz" },
    )

    @Test
    fun silesia() = day(
        "silesia",
        listOf("", "-1353", "-1454").map { "silesia-ring-2026-09-27$it-racechrono.vbo.gz" },
    )
}
