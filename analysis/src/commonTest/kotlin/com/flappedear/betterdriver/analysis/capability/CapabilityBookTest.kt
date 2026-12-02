@file:Suppress("MagicNumber") // A made-up car's sessions and what is kept of them.

package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.newTestDir
import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import com.flappedear.betterdriver.analysis.weather.SessionConditions
import com.flappedear.betterdriver.analysis.weather.Surface
import com.flappedear.betterdriver.io.CoreFiles
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CapabilityBookTest {
    private val car = TrueCar()
    private val dry = Conditions(Surface.Dry, "Semi Slick", airC = 24.0, source = "driver", atUtcMillis = Start)
    private val wet = Conditions(Surface.Wet, "semi slick", airC = 14.0, source = "driver", atUtcMillis = Start + Hour)
    private val json = Json { encodeDefaults = true }

    /** One lap of one corner: one braking, one pull and one left turn, seen once. */
    private fun oneCorner(id: String, startUtcMillis: Long, seed: Int, pedals: Boolean = true): CapabilityModel {
        val options = DriveOptions(laps = 1, seed = seed, turns = listOf(Turn(70.0, true, 130.0)))
        return estimateCapability(syntheticDrive(car, options).samples(pedals), dry, id, startUtcMillis, laps = 1)
    }

    private fun session(car: TrueCar, conditions: Conditions, id: String, turns: List<Turn> = DriveOptions.Lap) =
        estimateCapability(
            syntheticDrive(car, DriveOptions(turns = turns)).samples(),
            conditions, id, conditions.atUtcMillis!!, laps = 8,
        )

    @Test
    fun conditionsAreKeyedBySurfaceAndTyre() {
        assertEquals("dry/semi-slick", dry.key)
        assertEquals("wet/semi-slick", wet.key)
        assertEquals("damp/-", Conditions(Surface.Damp).key)
        // The temperature and the source drift through a day: the same model.
        assertEquals(dry.key, dry.copy(airC = 31.0, trackC = 44.0, source = "weather", atUtcMillis = 5).key)
        assertNotEquals(dry.key, dry.copy(tyre = "road").key)
        val weather = SessionConditions(12.0, 16.0, null, null, null, 1.2, null, null, Surface.Wet, "rain")
        assertEquals(
            Conditions(Surface.Wet, "road", airC = 14.0, source = Conditions.SourceWeather, atUtcMillis = Start),
            conditionsOf(weather, "road", Start),
        )
        assertNull(conditionsOf(weather.copy(surface = null), "road", Start))
    }

    @Test
    fun rainAfterADrySessionDoesNotUseTheDryEnvelope() {
        val dryModel = session(car, dry, "dry-1")
        val book = CapabilityBook("frs").with(dryModel)
        // It rains: nothing was driven in the wet, so nothing is known, whatever the dry model says.
        val unknown = book.modelFor(wet)
        assertEquals(wet, unknown.conditions)
        assertTrue(unknown.envelope.bands.all { b -> b.limits.all { it.basis == LimitBasis.Unknown } })
        assertFalse(unknown.envelope.known)
        assertTrue(unknown.sources.isEmpty())
        assertNull(book.stored(wet))
        assertNull(demonstrated(unknown.envelope, 110 / 3.6, Axis.Brake))
        assertEquals(dryModel, book.modelFor(dry))

        // A wet session, with six tenths of the grip, gets a model of its own.
        val slow = listOf(Turn(50.0, true, 110.0), Turn(70.0, false, 130.0))
        val wetModel = session(car.onGrip(0.6), wet, "wet-1", slow)
        val both = book.with(wetModel)
        assertEquals(listOf("dry/semi-slick", "wet/semi-slick"), both.models.map { it.conditions.key })
        assertEquals(dryModel, both.modelFor(dry))
        assertEquals(LimitBasis.Demonstrated, both.modelFor(dry).envelope.limit(110 / 3.6, Axis.Brake).basis)
        val wetBrake = both.modelFor(wet).envelope.limit(90 / 3.6, Axis.Brake)
        assertEquals(LimitBasis.Demonstrated, wetBrake.basis)
        assertEquals(0.6, wetBrake.g, 0.03)
        assertEquals(1.0, both.modelFor(dry).envelope.limit(90 / 3.6, Axis.Brake).g, 0.03)
        assertEquals(0.57, demonstrated(both.modelFor(wet).envelope, 50 / 3.6, Axis.Left)!!, 0.03)
        assertEquals(0.95, demonstrated(both.modelFor(dry).envelope, 50 / 3.6, Axis.Left)!!, 0.03)
        assertEquals(listOf("wet-1"), both.modelFor(wet).sources.map { it.sessionId })
    }

    @Test
    fun twoSessionsOfTheSameConditionsMerge() {
        val first = oneCorner("s1", Start, seed = 1)
        val second = oneCorner("s2", Start + Hour, seed = 2, pedals = false)
        assertNull(demonstrated(first.envelope, 110 / 3.6, Axis.Brake))
        assertNull(demonstrated(second.envelope, 110 / 3.6, Axis.Brake))

        val merged = first.merged(second)
        // Seen once in each session is seen twice: the lower of the two is the limit.
        val brake = merged.envelope.limit(110 / 3.6, Axis.Brake)
        assertEquals(GgvLimit(brake.g, LimitBasis.Demonstrated, 2, brake.spreadG), brake)
        val each = listOf(first, second).map { it.envelope.limit(110 / 3.6, Axis.Brake).g }
        assertEquals(each.min(), brake.g, 0.0006)
        assertEquals(LimitBasis.Demonstrated, merged.envelope.limit(70 / 3.6, Axis.Left).basis)
        assertEquals(AxisCounts(brake = 2, drive = 2, left = 2, right = 0), merged.manoeuvres)
        assertEquals(listOf("s1", "s2"), merged.sources.map { it.sessionId })
        assertEquals(first.samples + second.samples, merged.samples)
        // The pedal was seen in one session only: the limit is not pedal-confirmed any more.
        assertTrue(first.brakeConfirmed)
        assertFalse(merged.brakeConfirmed)
        assertFalse(merged.driveConfirmed)
        // Two laps in all: a limit reached twice, but no ceiling yet.
        assertFalse(merged.atLimit(Axis.Brake))
        assertEquals(envelopeVersion(merged.envelope), merged.modelVersion)

        // The order does not matter, and a session counts once.
        assertEquals(merged, second.merged(first))
        assertEquals(merged, merged.merged(second))
        assertEquals(merged, merged.merged(first))
        assertEquals(merged, CapabilityBook("frs").with(first).with(second).with(first).modelFor(dry))
        assertEquals(first, CapabilityModel.unknown(dry).merged(first))
        assertEquals(first, first.merged(CapabilityModel.unknown(dry)))
        assertFailsWith<IllegalArgumentException> { first.merged(CapabilityModel.unknown(wet)) }
    }

    @Test
    fun theModelVersionChangesWithTheEnvelopeAndOnlyWithIt() {
        val first = oneCorner("s1", Start, seed = 1)
        assertEquals(8, first.modelVersion.length)
        assertEquals(first.modelVersion, oneCorner("again", Start + 5, seed = 1).modelVersion)
        // A cruise adds a session and no manoeuvre: the same envelope, the same version.
        val n = 600
        val cruise = estimateCapability(
            CarSamples(DoubleArray(n) { it * 0.05 }, DoubleArray(n) { 25.0 }, DoubleArray(n), DoubleArray(n)),
            dry, "cruise", Start + Hour,
        )
        val same = first.merged(cruise)
        assertEquals(2, same.sources.size)
        assertEquals(first.envelope, same.envelope)
        assertEquals(first.modelVersion, same.modelVersion)
        // Another session's manoeuvres change the limits, and with them the version.
        val more = first.merged(oneCorner("s2", Start + Hour, seed = 2))
        assertNotEquals(first.envelope, more.envelope)
        assertNotEquals(first.modelVersion, more.modelVersion)
        // One limit a thousandth of a g apart is another envelope.
        val band = first.envelope.bands.first()
        val nudged = first.envelope.copy(
            bands = listOf(band.copy(brake = band.brake.copy(g = band.brake.g + 0.001))) + first.envelope.bands.drop(1),
        )
        assertNotEquals(first.modelVersion, envelopeVersion(nudged))
        assertNotEquals(first.modelVersion, envelopeVersion(first.envelope.copy(blend = 2.0)))
    }

    @Test
    fun aModelSurvivesJson() {
        val model = session(car, dry, "dry-1")
        val text = json.encodeToString(CapabilityModel.serializer(), model)
        assertTrue("\"format\":\"betterdriver-capability\"" in text && "\"version\":1" in text)
        assertTrue("\"algorithm\":\"$CapabilityAlgorithm\"" in text)
        assertEquals(model, json.decodeFromString(CapabilityModel.serializer(), text))
        val book = CapabilityBook("frs").with(model).with(CapabilityModel.unknown(wet))
        val bookText = json.encodeToString(CapabilityBook.serializer(), book)
        assertEquals(book, json.decodeFromString(CapabilityBook.serializer(), bookText))
        println("A model of ${model.sources.single().samples} samples is ${text.length} characters of JSON")
    }

    @Test
    fun theStoreKeepsOneBookPerCar() {
        val dir = newTestDir("capability-store")
        val store = CapabilityStore(dir)
        assertNull(store.get("frs"))
        val book = CapabilityBook("frs").with(oneCorner("s1", Start, seed = 1))
        assertTrue(store.save(book))
        assertFalse(store.save(book))
        assertEquals(book, store.get("frs"))
        assertEquals(book, CapabilityStore(dir).get("frs"))
        assertNull(store.get("other"))
        val more = book.with(oneCorner("s2", Start + Hour, seed = 2))
        assertTrue(store.save(more))
        assertEquals(more, store.get("frs"))
        assertTrue(store.delete("frs"))
        assertNull(store.get("frs"))
        assertTrue(store.delete("frs"))
        assertFailsWith<IllegalArgumentException> { store.get("../frs") }
    }

    @Test
    fun anythingButThisFormatAndVersionReadsAsMissing() {
        val dir = newTestDir("capability-versions")
        val store = CapabilityStore(dir)
        val model = oneCorner("s1", Start, seed = 1)
        val book = CapabilityBook("frs").with(model)
        fun write(text: String) = CoreFiles.writeTextAtomically(CoreFiles.join(dir, "frs.json"), text)
        fun write(other: CapabilityBook) = write(json.encodeToString(CapabilityBook.serializer(), other))
        write(book)
        assertEquals(book, store.get("frs"))
        write(book.copy(version = 2))
        assertNull(store.get("frs"))
        write(book.copy(format = "betterdriver-line-plan"))
        assertNull(store.get("frs"))
        write(book.copy(models = listOf(model.copy(version = 2))))
        assertNull(store.get("frs"))
        write(book.copy(models = listOf(model.copy(format = "something-else"))))
        assertNull(store.get("frs"))
        // Another car's book under this car's name, half a file, an envelope no envelope can be, and no JSON at all.
        write(book.copy(carId = "gt86"))
        assertNull(store.get("frs"))
        write(json.encodeToString(CapabilityBook.serializer(), book).dropLast(40))
        assertNull(store.get("frs"))
        write(json.encodeToString(CapabilityBook.serializer(), book).replace("\"blend\":1.0", "\"blend\":0.2"))
        assertNull(store.get("frs"))
        write("not a book")
        assertNull(store.get("frs"))
        // And the next save writes it again.
        assertTrue(store.save(book))
        assertEquals(book, store.get("frs"))
    }

    private companion object {
        /** 12:00 UTC on 1 Dec 2026. */
        const val Start = 1_796_126_400_000L
        const val Hour = 3_600_000L
    }
}
