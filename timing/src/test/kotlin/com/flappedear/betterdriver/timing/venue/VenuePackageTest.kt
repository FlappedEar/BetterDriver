@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.GeoPoint
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The venue package as data (FBBD-511): its file, its store and the hash of its geometry. */
class VenuePackageTest {
    private val venue = TestVenues.fork()

    private fun tempDir(): File = Files.createTempDirectory("venues").toFile().also { it.deleteOnExit() }

    @Test
    fun `a venue survives its file unchanged`() {
        val text = VenueJson.encode(venue)
        val back = VenueJson.decodeOrNull(text)
        assertEquals(venue, back)
        assertEquals(venue.geometryVersion, back?.geometryVersion)
        assertTrue("\"format\":\"betterdriver-venue\"" in text && "\"version\":1" in text)
    }

    @Test
    fun `anything but this format and version is no venue`() {
        val text = VenueJson.encode(venue)
        assertNull(VenueJson.decodeOrNull(text.replace("\"version\":1", "\"version\":2")))
        assertNull(VenueJson.decodeOrNull(text.replace("\"version\":1", "\"version\":0")))
        assertNull(VenueJson.decodeOrNull(text.replace("\"version\":1", "\"version\":\"1\"")))
        assertNull(VenueJson.decodeOrNull(text.replace("betterdriver-venue", "betterdriver-track")))
        assertNull(VenueJson.decodeOrNull(""))
        assertNull(VenueJson.decodeOrNull("[1, 2]"))
        assertNull(VenueJson.decodeOrNull("{\"format\":\"betterdriver-venue\",\"version\":1}"))
        assertNull(VenueJson.decodeOrNull(text.replace("\"toNode\":\"A\"", "\"toNode\":\"nowhere\"")))
        assertNull(VenueJson.decodeOrNull(text.dropLast(20)))
    }

    @Test
    fun `the store writes and reads venues`() {
        val dir = tempDir()
        val store = VenueStore(dir.path)
        assertNull(store.get("fork"))
        assertTrue(store.all().isEmpty())
        store.save(venue)
        assertEquals(venue, store.get("fork"))
        assertEquals(listOf("fork.venue.json"), dir.list()?.toList())
        store.save(venue.copy(name = "Renamed"))
        assertEquals("Renamed", store.get("fork")?.name)
        assertEquals(listOf(venue.copy(name = "Renamed")), VenueStore(dir.path).all())
        assertTrue(store.delete("fork"))
        assertFalse(store.delete("fork"))
        assertNull(store.get("fork"))
    }

    @Test
    fun `a file of another version reads as missing and stays where it is`() {
        val dir = tempDir()
        val store = VenueStore(dir.path)
        val file = File(dir, "fork.venue.json")
        file.writeText(VenueJson.encode(venue).replace("\"version\":1", "\"version\":2"))
        assertNull(store.get("fork"))
        assertTrue(store.all().isEmpty())
        assertTrue(file.exists())
        file.writeText("not json at all")
        assertNull(store.get("fork"))
        assertNull(store.get("../fork"))
        // A venue under another venue's file name is not that venue.
        File(dir, "other.venue.json").writeText(VenueJson.encode(venue))
        assertNull(store.get("other"))
    }

    @Test
    fun `the geometry version follows the geometry and nothing else`() {
        val version = venue.geometryVersion
        assertEquals(8, version.length)
        assertEquals(version, TestVenues.fork().geometryVersion)
        val renamed = venue.copy(name = "Another name", createdUtcMillis = 99, sources = emptyList())
        assertEquals(version, renamed.geometryVersion)
        val reordered = venue.copy(nodes = venue.nodes.reversed(), corridors = venue.corridors.reversed())
        assertEquals(version, reordered.geometryVersion)
        assertEquals(version, venue.copy(uncertain = venue.uncertain.map { it.copy(note = "x") }).geometryVersion)

        val first = venue.corridors.first()
        val edgeMoved = first.copy(left = first.left.mapIndexed { i, v -> if (i == 3) v + 0.01 else v })
        assertNotEquals(version, venue.copy(corridors = listOf(edgeMoved) + venue.corridors.drop(1)).geometryVersion)
        val lineMoved = first.copy(ys = first.ys.mapIndexed { i, v -> if (i == 3) v + 0.01 else v })
        assertNotEquals(version, venue.copy(corridors = listOf(lineMoved) + venue.corridors.drop(1)).geometryVersion)
        val oneWay = first.copy(directions = CorridorDirections.Forward)
        assertNotEquals(version, venue.copy(corridors = listOf(oneWay) + venue.corridors.drop(1)).geometryVersion)
        assertNotEquals(version, venue.copy(uncertain = emptyList()).geometryVersion)
        val nodeMoved = venue.nodes.map { if (it.id == "P0") it.copy(x = 101.0) else it }
        assertNotEquals(version, venue.copy(nodes = nodeMoved).geometryVersion)
        assertNotEquals(version, venue.copy(origin = GeoPoint(10.0, 10.00001)).geometryVersion)
    }

    @Test
    fun `a venue that breaks its own rules cannot be made`() {
        val first = venue.corridors.first()
        val bad = listOf<() -> Any>(
            { first.copy(left = first.left.map { 0.0 }) },
            { first.copy(xs = first.xs.drop(1)) },
            { venue.copy(corridors = venue.corridors + first) },
            { venue.copy(corridors = listOf(first.copy(toNode = "Z"))) },
            { venue.copy(id = "a/b") },
            { venue.copy(uncertain = listOf(UncertainZone("Q", 0.0, 1.0, UncertainKind.Unreadable))) },
        )
        bad.forEach { make -> assertTrue(runCatching { make() }.exceptionOrNull() is IllegalArgumentException) }
    }
}
