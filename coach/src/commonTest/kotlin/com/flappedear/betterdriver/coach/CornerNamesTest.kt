@file:Suppress("MagicNumber")

package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.track.SegmentKind
import com.flappedear.betterdriver.timing.track.SegmentShape
import com.flappedear.betterdriver.timing.track.TrackRevision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The coach says the track's corner numbers everywhere, and a corner's name only when the driver gave
 * it one (FBBD-503); a track whose corners have no names (Silesia Ring) is said by numbers alone.
 */
class CornerNamesTest {
    private val sim = SimCircuit()

    /** As in [CornerIdentityTest]: corners 1–2 (a chain), 3, 4 and 5; ids c1 to c4. */
    private val identity: TrackRevision = run {
        val path = (0 until (sim.length / 2).toInt()).map { sim.xy(it * 2.0) }
        val bends = sim.apexes.map { it - sim.arc / 2 to it + sim.arc / 2 }
        val shapes = bends.flatMapIndexed { k, (start, end) ->
            val next = bends[(k + 1) % bends.size].first
            listOf(
                SegmentShape(SegmentKind.Corner, start, end, corners = if (k == 0) 2 else 1),
                SegmentShape(SegmentKind.Straight, end, next),
            )
        }
        TrackRevision.first(sim.frame, path, closed = true, shapes)
    }

    /** The same corners, the driver having named corner 3 (id c2). */
    private val named = labelled("c2", "Remus")
    private fun labelled(id: String, label: String) =
        identity.copy(segments = identity.segments.map { if (it.id == id) it.copy(label = label) else it })
    private val track = sim.track().copy(identity = identity)
    private val frame = assertNotNull(lapFrame(track))

    private fun reference(): CoachReference {
        val laps = tracedLaps(track, sim.drive(List(3) { SimCircuit.Pace() }).fixes.asSequence())
        return assertNotNull(buildReference(track, listOf(SessionLaps("earlier", laps))))
    }

    @Test
    fun `a corner the driver named is said by its name - the others by number`() {
        val corners = CueEngine(track.copy(identity = named), CoachSettings(Verbosity.Full), reference()).corners
        assertEquals(listOf(null, "Remus", null, null), corners.map { it.name })
        assertEquals(listOf(1, 3, 4, 5), corners.map { it.label })
        assertEquals("Remus, brake earlier", Phrases.corner(corners[1], Advice.BrakeEarlier()))
        assertEquals("Turn 4, brake earlier", Phrases.corner(corners[2], Advice.BrakeEarlier()))
        assertTrue(PolishPhrases.corner(corners[1], Advice.BrakeEarlier()).startsWith("Remus, "))
        assertTrue(PolishPhrases.corner(corners[2], Advice.BrakeEarlier()).startsWith("Czwórka, "))
        assertEquals("Remus, best yet", Phrases.praise(corners[1], Praise.BestYet))
        assertEquals("Remus, najlepiej dotąd", PolishPhrases.praise(corners[1], Praise.BestYet))
        // A name has no pre-rendered clip: the cue is said by live text-to-speech; numbers keep their clips.
        assertFalse(CueClips.covers(Phrases.corner(corners[1], Advice.BrakeEarlier())))
        assertTrue(CueClips.covers(Phrases.corner(corners[2], Advice.BrakeEarlier())))
    }

    @Test
    fun `a track without names - Silesia Ring - says numbers only as before`() {
        val corners = CueEngine(track, CoachSettings(Verbosity.Full), reference()).corners
        assertTrue(corners.all { it.name == null })
        assertEquals("Turn 3, brake earlier", Phrases.corner(corners[1], Advice.BrakeEarlier()))
        assertEquals("Trójka, najlepiej dotąd", PolishPhrases.praise(corners[1], Praise.BestYet))
        assertEquals("Today, turns 3, 1 and 4", Phrases.plan(listOf(3, 1, 4), listOf(null, null, null)))
        // Without any identity, the coach's own numbers and no names.
        assertTrue(CueEngine(sim.track(), CoachSettings(Verbosity.Full), reference()).corners.all { it.name == null })
    }

    @Test
    fun `the out-lap plan and the short form say the name too`() {
        assertEquals("Today, Remus and turn 1", Phrases.plan(listOf(3, 1), listOf("Remus", null)))
        assertEquals("Today, Remus", Phrases.plan(listOf(3), listOf("Remus")))
        assertEquals("Dzisiaj, Remus, Jedynka", PolishPhrases.plan(listOf(3, 1), listOf("Remus", null)))
        val advice = Advice.BrakeLater(10, at = 100)
        val text = "Remus, brake 10 metres later, 100 before the turn"
        val cue = Cue(1, 0, 3, CueKind.Corner, text, 2, advice, turn = 3, turnName = "Remus")
        assertEquals("Remus, brake 10 metres later", Phrases.shortCorner(cue))
        assertEquals("Remus, hamuj 10 metrów później", PolishPhrases.shortCorner(cue.copy(text = "")))
        assertEquals("Turn 3, brake 10 metres later", Phrases.shortCorner(cue.copy(turnName = null)))
    }

    @Test
    fun `only the first braking corner of a named chain takes the name`() {
        val chain = labelled("c1", "Esses")
        val r = reference()
        val corners = identifyCorners(r.corners, r.path(), frame, chain)
        // The chain c1 holds one braking corner here: it is named; a second one would say its number.
        assertEquals("Esses", corners.first { it.cornerId == "c1" }.name)
        val twice = identifyCorners(listOf(corners[0], corners[0].copy(number = 9)), r.path(), frame, chain)
        assertEquals(listOf("Esses", null), twice.map { it.name })
        assertEquals(listOf(1, 2), twice.map { it.label })
    }

    @Test
    fun `a corner off the centreline is said by the track corner it lies in - not the coach's count`() {
        val r = reference()
        val path = r.path()
        val starts = assertNotNull(identity.place(frame, path.points, path.along))
        val corners = identifyCorners(r.corners, path, frame, identity)
        val lap = path.lengthMeters
        // At each apex, the track corner's number, as the matched corners say.
        corners.forEach { c ->
            assertEquals(c.label, numberAlong(identity, starts, c.apexAt, lap), "corner ${c.number}")
        }
        // On a straight, the nearer corner: just after corner 3 ends, 3; just before corner 4 starts, 4.
        val straight = identity.segments.indexOfFirst { it.kind == SegmentKind.Straight && it.number == 2 }
        val from = starts[straight]
        val to = starts[straight + 1]
        assertEquals(3, numberAlong(identity, starts, from + 1, lap))
        assertEquals(4, numberAlong(identity, starts, to - 1, lap))
        // Starts that are not in lap order: no number to give, the coach's own stays.
        val swapped = starts.toMutableList().also { val t = it[2]; it[2] = it[3]; it[3] = t }
        assertNull(numberAlong(identity, swapped, 10.0, lap))
    }

    @Test
    fun `a corner across the start-finish line is found on both sides of it`() {
        val r = reference()
        val path = r.path()
        val lap = path.lengthMeters
        val starts = assertNotNull(identity.place(frame, path.points, path.along))
        // Corners 1–2 start 10 m before the line: the lap's first metres are still in them.
        val across = starts.mapIndexed { i, m -> if (i == 0) (lap - 10.0) else m }
        assertEquals(1, numberAlong(identity, across, 5.0, lap))
        assertEquals(1, numberAlong(identity, across, lap - 5.0, lap))
    }
}
