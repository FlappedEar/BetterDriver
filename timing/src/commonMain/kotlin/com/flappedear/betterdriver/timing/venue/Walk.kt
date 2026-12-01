package com.flappedear.betterdriver.timing.venue

private const val BitsPerWord = 64

/**
 * The directed edges a hypothesis drove, the newest last, and what they say about the layout
 * (FBBD-511). Only the last lap and one edge more are kept ([tail], as edge indices of the
 * [VenueGraph]): that is all a layout can be told from. [fits] has a bit for every layout that still
 * fits the walk and [closed] is the index of the layout the walk drove all the way round and came back
 * onto, -1 when it has not closed one.
 */
internal class Walk(val tail: IntArray, private val fits: LongArray, val closed: Int) {
    private val hash = tail.contentHashCode()

    /** The edge the walk is on now. */
    val edge: Int get() = tail[tail.size - 1]

    fun fits(layout: Int): Boolean = fits[layout / BitsPerWord] and (1L shl (layout % BitsPerWord)) != 0L

    /** Adds the layouts this walk fits to [into]. */
    fun addFits(into: LongArray) {
        for (i in fits.indices) into[i] = into[i] or fits[i]
    }

    /** Whether [other] is on the same edge after the same recent edges: one of the two is enough. */
    fun sameAs(other: Walk): Boolean = hash == other.hash && tail.contentEquals(other.tail)
}

/**
 * Makes the [Walk]s of one graph (FBBD-511) and works out which layouts each fits.
 *
 * A layout fits a walk by the longest run of the walk's newest edges that is a stretch of the layout's
 * cycle. The layouts with the longest run of all are the ones that fit: after a change of layout the
 * old laps no longer match anything, and only the edges since the change count. A [CorridorKind.Pit]
 * edge is in no layout, so a run never reaches back past the pits, and on a pit edge every layout fits.
 * A walk has closed a layout when its run is longer than the layout itself: the whole cycle was driven
 * and the car is back on an edge of it.
 */
internal class WalkBook(graph: VenueGraph) {
    private val cycles = graph.layoutEdges

    /** Where each edge is in each layout's cycle, -1 when it is not in it. */
    private val places = cycles.map { cycle ->
        IntArray(graph.edgeCount) { -1 }.also { place -> cycle.forEachIndexed { i, edge -> place[edge] = i } }
    }

    /** One lap of the longest layout and the edge that closes it. */
    private val tailEdges = (cycles.maxOfOrNull { it.size } ?: 0) + 1

    /** How many words a set of layouts takes. */
    val words: Int = (cycles.size + BitsPerWord - 1) / BitsPerWord

    /** A walk that starts on [edge] knowing nothing of how the car came there. */
    fun start(edge: Int): Walk = walk(intArrayOf(edge))

    /** [walk] gone on onto [edge]. */
    fun extend(walk: Walk, edge: Int): Walk {
        val from = maxOf(0, walk.tail.size + 1 - tailEdges)
        val kept = walk.tail.size - from
        return walk(IntArray(kept + 1) { if (it < kept) walk.tail[it + from] else edge })
    }

    private fun walk(tail: IntArray): Walk {
        val runs = IntArray(cycles.size) { run(it, tail) }
        val longest = runs.maxOrNull() ?: 0
        val fits = LongArray(words)
        var closed = -1
        for (layout in runs.indices) {
            if (runs[layout] == longest) {
                fits[layout / BitsPerWord] = fits[layout / BitsPerWord] or (1L shl (layout % BitsPerWord))
                if (longest > cycles[layout].size) closed = layout
            }
        }
        return Walk(tail, fits, closed)
    }

    /** How many of the newest edges of [tail] are a stretch of layout [layout], ending on its newest edge. */
    private fun run(layout: Int, tail: IntArray): Int {
        val cycle = cycles[layout]
        var place = places[layout][tail[tail.size - 1]]
        var length = 0
        while (place >= 0 && length < tail.size && cycle[place] == tail[tail.size - 1 - length]) {
            length++
            place = (place + cycle.size - 1) % cycle.size
        }
        return length
    }
}
