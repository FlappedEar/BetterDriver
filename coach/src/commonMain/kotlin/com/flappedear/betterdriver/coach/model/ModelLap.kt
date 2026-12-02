package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.analysis.sim.Complex
import com.flappedear.betterdriver.analysis.sim.ComplexOptions
import com.flappedear.betterdriver.analysis.sim.Corridor
import com.flappedear.betterdriver.analysis.sim.evenCorridor
import com.flappedear.betterdriver.analysis.sim.findComplexes
import com.flappedear.betterdriver.timing.venue.DirectedEdge
import com.flappedear.betterdriver.timing.venue.VenueLayout
import com.flappedear.betterdriver.timing.venue.LayoutPosition
import com.flappedear.betterdriver.timing.venue.MutedZone
import com.flappedear.betterdriver.timing.venue.VenueGraph

/**
 * Today's lap as the model line works on it (FBBD-514): the venue's corridors of the decided
 * [layout] joined in driving order into one closed [corridor] with even stations, and its
 * [complexes]. Lap metres count from the start of the layout's first edge.
 */
class ModelLap private constructor(
    val layout: VenueLayout,
    val corridor: Corridor,
    val complexes: List<Complex>,
    private val graph: VenueGraph,
    private val edgeStarts: DoubleArray,
) {
    val lengthMeters: Double get() = corridor.centre.length

    /** Metres from one station to the next. */
    val stationMeters: Double get() = lengthMeters / corridor.size

    /** Where [position] is round the lap, metres; null on an edge that is not of this layout (the pit lane). */
    fun lapMeters(position: LayoutPosition): Double? {
        val i = layout.edges.indexOf(position.edge)
        return if (i < 0) null else (edgeStarts[i] + position.alongMeters).coerceIn(0.0, lengthMeters)
    }

    /**
     * Whether any of [zones] lies where [complex]'s line may change: no line is advised where the
     * map does not know the road. A zone only on the way to the horizon mutes nothing: the line
     * there is the driven one.
     */
    fun muted(complex: Complex, zones: List<MutedZone>): Boolean {
        val from = (complex.firstStation + complex.span.from) * stationMeters
        val to = (complex.firstStation + complex.span.gate) * stationMeters
        return zones.any { zone ->
            val span = lapSpan(zone) ?: return@any false
            // A complex across the start counts on past the lap's end.
            overlaps(from, to, span.first, span.second) ||
                overlaps(from, to, span.first + lengthMeters, span.second + lengthMeters)
        }
    }

    /** [zone], counted in its corridor's own metres, as lap metres from..to; null for a corridor not of this layout. */
    private fun lapSpan(zone: MutedZone): Pair<Double, Double>? {
        val i = layout.edges.indexOfFirst { it.corridorId == zone.corridorId }
        if (i < 0) return null
        val edge = layout.edges[i]
        val length = graph.lengthMeters(edge)
        val a = if (edge.forward) zone.fromMeters else length - zone.toMeters
        val b = if (edge.forward) zone.toMeters else length - zone.fromMeters
        return edgeStarts[i] + a to edgeStarts[i] + b
    }

    private fun overlaps(from: Double, to: Double, otherFrom: Double, otherTo: Double) =
        otherFrom <= to && otherTo >= from

    companion object {
        /** The lap of [layout] on [graph]; null when its corridors do not make a lap a search can use. */
        fun of(graph: VenueGraph, layout: VenueLayout, options: ComplexOptions = ComplexOptions()): ModelLap? {
            val xs = mutableListOf<Double>()
            val ys = mutableListOf<Double>()
            val lefts = mutableListOf<Double>()
            val rights = mutableListOf<Double>()
            val starts = DoubleArray(layout.edges.size)
            var along = 0.0
            for ((e, edge) in layout.edges.withIndex()) {
                val g = graph.geometry(edge)
                starts[e] = along
                along += g.lengthMeters
                // Each edge ends on the node the next one starts on: its last station is left to that one.
                for (i in 0 until g.stations - 1) {
                    val p = g.station(i)
                    xs += p.x
                    ys += p.y
                    lefts += g.leftAt(i)
                    rights += g.rightAt(i)
                }
            }
            if (xs.size < MinLapPoints || along < MinLapMeters) return null
            val corridor = evenCorridor(
                xs.toDoubleArray(), ys.toDoubleArray(), lefts.toDoubleArray(), rights.toDoubleArray(), closed = true,
            )
            return ModelLap(layout, corridor, findComplexes(corridor, options), graph, starts)
        }

        private const val MinLapPoints = 8

        /** A lap shorter than this is a car park, not a track. */
        private const val MinLapMeters = 200.0
    }
}

/** The edges of a layout, for a log line. */
internal fun VenueLayout.text(): String = edges.joinToString("") { e: DirectedEdge -> e.toString() }
