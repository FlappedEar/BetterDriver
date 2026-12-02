package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.timing.geo.LocalFrame

/** The most edges a layout found by [VenueGraph.layouts] has: far more junctions than any circuit. */
const val MaxLayoutEdges = 64

/**
 * The most layouts [VenueGraph.layouts] lists. A venue with every link ever built has a few dozen;
 * the limit keeps a wrongly drawn graph from taking the memory.
 */
const val MaxLayouts = 256

/**
 * A venue as a directed graph (FBBD-511). A directed edge is a corridor driven one of the ways its
 * [CorridorDirections] allow; from the end of one the car goes on along any directed edge that leaves
 * that node, except straight back along the corridor it came on. Built once per venue; it does not
 * change.
 */
@Suppress("TooManyFunctions") // One small question about the graph each.
class VenueGraph(val venue: VenuePackage) {
    /** The frame the venue's metres are in. */
    val frame = LocalFrame(venue.origin)

    private val corridors = venue.corridors
    private val corridorIndex = corridors.withIndex().associate { (i, c) -> c.id to i }
    private val nodeIndex = venue.nodes.withIndex().associate { (i, n) -> n.id to i }
    private val allowed = BooleanArray(corridors.size * 2) { allows(corridors[it / 2].directions, it % 2 == 0) }
    private val geometries: List<EdgeGeometry> = corridors.flatMap { c ->
        val forward = EdgeGeometry(
            c.xs.toDoubleArray(),
            c.ys.toDoubleArray(),
            c.left.toDoubleArray(),
            c.right.toDoubleArray(),
        )
        listOf(forward, forward.reversed())
    }
    private val next: List<IntArray> = geometries.indices.map { edge ->
        val node = endNodeOf(edge)
        geometries.indices.filter { allowed[it] && startNodeOf(it) == node && it != (edge xor 1) }.toIntArray()
    }
    private val directed = geometries.indices.map { DirectedEdge(corridors[it / 2].id, it % 2 == 0) }
    private val search by lazy { LayoutSearch(this).run() }

    /** How many directed edges there are counting both ways of every corridor, allowed or not. */
    internal val edgeCount: Int get() = geometries.size

    /** Every directed edge the venue allows. */
    val edges: List<DirectedEdge> = geometries.indices.filter { allowed[it] }.map(::edgeAt)

    /** The directed edges that leave node [nodeId]. */
    fun outgoing(nodeId: String): List<DirectedEdge> {
        val node = requireNotNull(nodeIndex[nodeId]) { "no node $nodeId" }
        return geometries.indices.filter { allowed[it] && startNodeOf(it) == node }.map(::edgeAt)
    }

    /** Where the car can go at the end of [after]: every edge leaving that node but the way back. */
    fun next(after: DirectedEdge): List<DirectedEdge> = next[indexOf(after)].map(::edgeAt)

    /** The node [edge] starts at. */
    fun startNode(edge: DirectedEdge): String = venue.nodes[startNodeOf(indexOf(edge))].id

    /** The node [edge] ends at. */
    fun endNode(edge: DirectedEdge): String = venue.nodes[endNodeOf(indexOf(edge))].id

    /** The corridor [edge] drives. */
    fun corridor(edge: DirectedEdge): VenueCorridor = corridors[indexOf(edge) / 2]

    /** The geometry of [edge] in the order it is driven. */
    fun geometry(edge: DirectedEdge): EdgeGeometry = geometries[indexOf(edge)]

    fun lengthMeters(edge: DirectedEdge): Double = geometry(edge).lengthMeters

    /**
     * Metres along the corridor in its own order (from its first node) of the place [alongMeters]
     * along [edge]: what [UncertainZone] and [MutedZone] count in.
     */
    fun corridorMeters(edge: DirectedEdge, alongMeters: Double): Double = corridorMeters(indexOf(edge), alongMeters)

    /**
     * Every layout of the venue: every cycle of directed edges that passes no node twice, uses no
     * [CorridorKind.Pit] corridor and has at most [MaxLayoutEdges] edges, each direction on its own.
     * At most [MaxLayouts]; [layoutsComplete] says whether that was all of them.
     */
    fun layouts(): List<VenueLayout> = search.layouts

    /** False when [layouts] stopped at [MaxLayouts] and the venue has more. */
    val layoutsComplete: Boolean get() = search.complete

    /** The layouts as edge indices, in the order of [layouts]. */
    internal val layoutEdges: List<IntArray> get() = search.cycles

    internal fun indexOf(edge: DirectedEdge): Int {
        val corridor = requireNotNull(corridorIndex[edge.corridorId]) { "no corridor ${edge.corridorId}" }
        return corridor * 2 + if (edge.forward) 0 else 1
    }

    internal fun edgeAt(index: Int): DirectedEdge = directed[index]

    internal fun isAllowed(index: Int): Boolean = allowed[index]

    internal fun geometryAt(index: Int): EdgeGeometry = geometries[index]

    internal fun nextAt(index: Int): IntArray = next[index]

    internal fun corridorAt(index: Int): VenueCorridor = corridors[index / 2]

    internal fun startNodeOf(index: Int): Int =
        nodeIndex.getValue(if (index % 2 == 0) corridors[index / 2].fromNode else corridors[index / 2].toNode)

    internal fun endNodeOf(index: Int): Int = startNodeOf(index xor 1)

    internal fun corridorMeters(index: Int, alongMeters: Double): Double =
        if (index % 2 == 0) alongMeters else geometries[index].lengthMeters - alongMeters

    private fun allows(directions: CorridorDirections, forward: Boolean): Boolean = when (directions) {
        CorridorDirections.Both -> true
        CorridorDirections.Forward -> forward
        CorridorDirections.Backward -> !forward
    }
}

/** The layouts of a graph, found once (FBBD-511): every simple cycle, starting each at its lowest edge. */
internal class LayoutSearch(private val graph: VenueGraph) {
    class Found(val layouts: List<VenueLayout>, val cycles: List<IntArray>, val complete: Boolean)

    private val cycles = ArrayList<IntArray>()
    private val path = ArrayList<Int>()
    private val visited = BooleanArray(graph.venue.nodes.size)
    private var complete = true

    fun run(): Found {
        for (first in 0 until graph.edgeCount) {
            if (usable(first)) follow(first, first)
        }
        return Found(cycles.map { cycle -> VenueLayout.of(cycle.map(graph::edgeAt)) }, cycles, complete)
    }

    private fun usable(edge: Int) = graph.isAllowed(edge) && graph.corridorAt(edge).kind != CorridorKind.Pit

    /** Goes on from [edge] on a path that started with [first]; only edges above [first] are taken. */
    private fun follow(first: Int, edge: Int) {
        val node = graph.endNodeOf(edge)
        path.add(edge)
        if (node == graph.startNodeOf(first)) {
            if (cycles.size < MaxLayouts) cycles.add(path.toIntArray()) else complete = false
        } else if (!visited[node] && path.size < MaxLayoutEdges && complete) {
            visited[node] = true
            for (onward in graph.nextAt(edge)) {
                if (onward > first && usable(onward)) follow(first, onward)
            }
            visited[node] = false
        }
        path.removeAt(path.size - 1)
    }
}
