@file:Suppress("MagicNumber") // Arek's sessions and what they show.

package com.flappedear.betterdriver.analysis.real

import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.capability.Axis
import com.flappedear.betterdriver.analysis.capability.CapabilityBook
import com.flappedear.betterdriver.analysis.capability.CapabilityModel
import com.flappedear.betterdriver.analysis.capability.CarSamples
import com.flappedear.betterdriver.analysis.capability.Conditions
import com.flappedear.betterdriver.analysis.capability.LimitEvidence
import com.flappedear.betterdriver.analysis.capability.LongitudinalSource
import com.flappedear.betterdriver.analysis.capability.carSamplesOf
import com.flappedear.betterdriver.analysis.capability.estimateCapability
import com.flappedear.betterdriver.analysis.capability.highest
import com.flappedear.betterdriver.analysis.capability.limit
import com.flappedear.betterdriver.analysis.capability.table
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import com.flappedear.betterdriver.analysis.weather.Surface
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.timing.track.Track
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.measureTimedValue

/**
 * The capability model (FBBD-512) on Arek's FR-S sessions (RaceChrono, 10 Hz GNSS, the car's brake
 * and accelerator over OBD): the three of Silesia Ring on 27 Sep and the six of Jastrząb on 29 Aug.
 * Nobody measured this car's limits, so the test holds the model to what a road car on road tyres
 * can be: demonstrated limits between 0.3 and 1.5 g, a drive that falls with speed, manoeuvres in
 * every axis. The tables are printed for a reader; the surface of both days is assumed dry.
 */
class CapabilityRealTest {
    @TempDir
    lateinit var tmp: File

    private class Recorded(val name: String, val samples: CarSamples, val model: CapabilityModel)

    private fun models(files: List<String>, track: Track, conditions: Conditions): List<Recorded> {
        val store = SessionStore(File(tmp, "sessions"))
        return files.map { name ->
            val id = RealCorpus.import(store, File(tmp, "staging"), name, listOf(track)).id
            val session = telemetrySessionOf(store.read(id), track)
            val laps = analyzeSession(session).laps.timedLaps.size
            val samples = assertNotNull(carSamplesOf(session), name)
            val (model, took) = measureTimedValue { estimateCapability(samples, conditions, id, 0L, laps) }
            val short = name.substringBefore("-racechrono")
            println(
                "REAL $short: ${samples.size} samples, $laps laps, along from ${samples.longitudinalSource}, " +
                    "height ${samples.altitudeMeters != null}, brake ${samples.hasBrake}, " +
                    "throttle ${samples.hasThrottle}; estimated in $took\n${model.table()}",
            )
            Recorded(short, samples, model)
        }
    }

    private fun assertSane(model: CapabilityModel) {
        for (axis in Axis.entries) assertTrue(model.manoeuvres.of(axis) > 0, "$axis in ${model.table()}")
        val shown = model.envelope.bands.flatMap { b -> Axis.entries.map { Triple(b.speedKmh, it, b.limit(it)) } }
            .filter { it.third.basis == LimitBasis.Demonstrated }
        assertTrue(shown.size >= 8, model.table())
        for ((kmh, axis, limit) in shown) {
            assertTrue(limit.manoeuvres >= 2 && limit.spreadG >= 0.03)
            if (axis == Axis.Drive) continue
            assertTrue(limit.g in 0.2..1.5, "$axis at $kmh: $limit")
            // A band he drives through often is one he uses: there the limit is a road car's. A slow band
            // with a handful of manoeuvres (the pit lane, a hairpin's exit) holds whatever was asked there.
            if (limit.manoeuvres >= 10) assertTrue(limit.g >= 0.3, "$axis at $kmh: $limit")
        }
        for (axis in listOf(Axis.Brake, Axis.Left, Axis.Right)) {
            val highest = assertNotNull(model.envelope.highest(axis))
            assertTrue(highest.g in 0.5..1.2, "$axis $highest")
        }
        // The drive is net of drag: from third gear on a road car pulls ever less. A band may sit 0.03 g
        // (the measurement's spread) over a slower one, no more.
        val drive = shown.filter { it.second == Axis.Drive && it.first >= 90.0 }.map { it.third.g }
        assertTrue(drive.size >= 2 && drive.all { it in 0.05..0.6 }, "drive $drive")
        drive.zipWithNext().forEach { (slower, faster) -> assertTrue(faster <= slower + 0.03, "drive $drive") }
        assertTrue(drive.last() < drive.first() - 0.05, "drive $drive")
        assertTrue(model.envelope.blend!! in 1.0..4.0)
    }

    @Test
    fun `a day at Silesia Ring gives one sane model, session by session and merged`() {
        val dry = Conditions(Surface.Dry, "road", source = "assumed", atUtcMillis = 0L)
        val sessions = models(RealCorpus.SILESIA_DAY, RealCorpus.silesiaTrack(), dry)
        sessions.forEach { assertSane(it.model) }
        // RaceChrono's files carry the car's pedals and a height; the accelerations are the GNSS's own.
        for (s in sessions) {
            assertTrue(s.samples.hasBrake && s.samples.hasThrottle, s.name)
            assertTrue(s.model.brakeConfirmed && s.model.driveConfirmed)
        }
        val day = sessions.fold(CapabilityBook("frs")) { book, s -> book.with(s.model) }.modelFor(dry)
        println("REAL Silesia Ring, the day merged:\n${day.table()}")
        assertSane(day)
        // He corners at 1 g and brakes at 0.7 to 0.8 g, lap after lap: a habit, not the tyres' limit.
        assertEquals(LimitEvidence.UnderGrip, day.evidence.brake)
        assertTrue(day.atLimit(Axis.Left) && day.atLimit(Axis.Right))
        assertEquals(3, day.sources.size)
        assertEquals(sessions.sumOf { it.model.manoeuvres.brake }, day.manoeuvres.brake)
        for (axis in Axis.entries) {
            fun shown(model: CapabilityModel) =
                model.envelope.bands.count { it.limit(axis).basis == LimitBasis.Demonstrated }
            val each = sessions.sumOf { shown(it.model) }
            val merged = shown(day)
            assertTrue(merged * sessions.size >= each, "$axis: the merged model demonstrates no less")
        }
    }

    @Test
    fun `a day at Jastrzab gives a sane model`() {
        val dry = Conditions(Surface.Dry, "road", source = "assumed", atUtcMillis = 0L)
        val sessions = models(RealCorpus.JASTRZAB_DAY, RealCorpus.jastrzabTrack(), dry)
        val day = sessions.fold(CapabilityBook("frs")) { book, s -> book.with(s.model) }.modelFor(dry)
        println("REAL Jastrzab, the day merged:\n${day.table()}")
        assertSane(day)
        assertEquals(LimitEvidence.UnderGrip, day.evidence.brake)
        assertEquals(6, day.sources.size)
        // RaceChrono's files reach the app without an accelerometer: the speed is used, the height corrects it.
        for (s in sessions) {
            assertEquals(LongitudinalSource.Speed, s.samples.longitudinalSource)
            assertTrue(s.model.gradeCorrected)
        }
    }
}
