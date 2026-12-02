package com.flappedear.betterdriver.timing.venue

/**
 * A corridor driven one way (FBBD-511): [forward] is from the corridor's first node to its second.
 * Written as the corridor id and '>' for forward, '<' for backward.
 */
data class DirectedEdge(val corridorId: String, val forward: Boolean) {
    /** The same corridor driven the other way. */
    fun reversed() = DirectedEdge(corridorId, !forward)

    override fun toString() = corridorId + if (forward) ">" else "<"
}

/**
 * One configuration of a venue driven one way round (FBBD-511): a closed cycle of directed edges. The
 * direction is part of it, so the same corridors driven the other way round are another layout
 * ([reversed]). Where the cycle is taken to start does not matter: two layouts are equal exactly when
 * they are the same cyclic sequence, and [edges] always starts at the same edge of it.
 */
class VenueLayout private constructor(val edges: List<DirectedEdge>) {
    /** The layout as text, the same for every rotation: the edges in order, separated by spaces. */
    val key: String = edges.joinToString(" ")

    /** The same corridors driven the other way round. */
    fun reversed(): VenueLayout = of(edges.asReversed().map { it.reversed() })

    operator fun contains(edge: DirectedEdge): Boolean = edge in edges

    override fun equals(other: Any?): Boolean = other is VenueLayout && other.edges == edges

    override fun hashCode(): Int = edges.hashCode()

    override fun toString(): String = key

    companion object {
        /** The layout that drives [cycle] in order and then starts again at its first edge. */
        fun of(cycle: List<DirectedEdge>): VenueLayout {
            require(cycle.isNotEmpty()) { "a layout needs an edge" }
            val rotations = cycle.indices.map { cycle.subList(it, cycle.size) + cycle.subList(0, it) }
            return VenueLayout(rotations.minBy { rotation -> rotation.joinToString(" ") })
        }
    }
}
