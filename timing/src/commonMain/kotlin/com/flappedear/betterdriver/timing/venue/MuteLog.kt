package com.flappedear.betterdriver.timing.venue

import kotlin.math.max
import kotlin.math.min

/**
 * Between two fixes the car is taken to have driven from one edge onto the next when it was within
 * this of the end of the first, metres: more than a fix apart at any speed, less than a jump to
 * another corridor.
 */
private const val JoinMeters = 50.0

/**
 * The stretches where line advice is muted (FBBD-511), as the car finds them: an [UncertainZone] that
 * may hide a chicane or has no known width, from the first time the car drives through it, and every
 * detour the followed hypothesis made. Zones only ever grow; two detours that touch are one zone.
 */
internal class MuteLog(private val graph: VenueGraph) {
    private val uncertain = graph.venue.uncertain
    private val seen = BooleanArray(uncertain.size)
    private var adopted: List<MutedZone>? = null
    private var lastEdge = -1
    private var lastAlong = 0.0

    /** The muted stretches so far. A new list whenever one is added, so a state can keep it. */
    var zones: List<MutedZone> = emptyList()
        private set

    /** Takes the hypothesis the car is followed on after a fix. */
    fun follow(h: Hypothesis) {
        if (h.zones !== adopted) {
            h.zones.forEach(::add)
            adopted = h.zones
        }
        if (h.edge == lastEdge) {
            drove(h.edge, min(lastAlong, h.along), max(lastAlong, h.along))
        } else {
            val length = if (lastEdge >= 0) graph.geometryAt(lastEdge).lengthMeters else 0.0
            val joined = lastEdge >= 0 && h.edge in graph.nextAt(lastEdge) &&
                length - lastAlong + h.along <= JoinMeters
            if (joined) drove(lastEdge, lastAlong, length)
            drove(h.edge, if (joined) 0.0 else h.along, h.along)
        }
        lastEdge = h.edge
        lastAlong = h.along
    }

    /** The car drove [fromAlong]..[toAlong] of [edge]: mutes the doubtful zones it passed through. */
    private fun drove(edge: Int, fromAlong: Double, toAlong: Double) {
        val corridor = graph.corridorAt(edge).id
        val a = graph.corridorMeters(edge, fromAlong)
        val b = graph.corridorMeters(edge, toAlong)
        for (i in uncertain.indices) {
            val zone = uncertain[i]
            val reason = reasonFor(zone.kind)
            val passed = zone.corridorId == corridor && min(a, b) <= zone.toMeters && max(a, b) >= zone.fromMeters
            if (passed && !seen[i] && reason != null) {
                seen[i] = true
                add(MutedZone(corridor, zone.fromMeters, zone.toMeters, reason))
            }
        }
    }

    private fun reasonFor(kind: UncertainKind): MuteReason? = when (kind) {
        UncertainKind.PossibleChicane -> MuteReason.PossibleChicane
        UncertainKind.WidthUnknown -> MuteReason.WidthUnknown
        UncertainKind.Unreadable -> null
    }

    /** Adds [zone], as one with the zones of the same corridor and reason it touches. */
    private fun add(zone: MutedZone) {
        val (touching, others) = zones.partition {
            it.corridorId == zone.corridorId && it.reason == zone.reason && it.overlaps(zone.fromMeters, zone.toMeters)
        }
        val from = min(zone.fromMeters, touching.minOfOrNull { it.fromMeters } ?: zone.fromMeters)
        val to = max(zone.toMeters, touching.maxOfOrNull { it.toMeters } ?: zone.toMeters)
        val merged = MutedZone(zone.corridorId, from, to, zone.reason)
        if (touching.size != 1 || touching[0] != merged) zones = others + merged
    }
}
