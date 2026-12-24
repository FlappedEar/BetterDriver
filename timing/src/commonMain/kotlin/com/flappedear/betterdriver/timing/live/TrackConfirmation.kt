package com.flappedear.betterdriver.timing.live

import com.flappedear.betterdriver.timing.circuits.CircuitList
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.distanceMeters
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackDetection
import com.flappedear.betterdriver.timing.track.detectTrack

/** FBBD-549. A position near a saved circuit is only a candidate, even if it is the nearest. */
internal class TrackConfirmation(val saved: List<Track>, private val directory: CircuitList) {
    val fixes = ArrayDeque<Fix>()
    private val continuity = GnssContinuity()
    private val candidates = saved.filter { it.timeable }.map(::Candidate)
    private var shared = emptyList<Candidate>()

    fun offer(fix: Fix): TrackDetection? {
        val last = fixes.lastOrNull()
        if (last != null && fix.tMicros <= last.tMicros) return null
        if (last != null && interrupted(last, fix)) {
            fixes.clear()
            shared = emptyList()
        }
        fixes.addLast(fix)
        // At a shared start keep enough history to time from the actual crossing, with a hard bound.
        val limit = if (shared.isEmpty()) RequiredFixes else MaxApproachFixes
        if (fixes.size > limit) fixes.removeFirst()
        return when {
            fixes.size < RequiredFixes -> null
            shared.isEmpty() -> start()
            else -> distinguish()
        }
    }

    private fun interrupted(a: Fix, b: Fix): Boolean {
        val step = b.tMicros - a.tMicros
        return continuity.isGap(step) || step > MaxStepMicros ||
            distanceMeters(a.point(), b.point()) > PositionSlackMeters + step * MaxMetersPerMicro
    }

    private fun start(): TrackDetection? {
        val near = candidates.filter { it.near(fixes.last()) }
        if (near.isEmpty()) {
            val found = detectTrack(fixes.last().point(), saved, directory)
            return found.takeIf {
                fixes.dropLast(1).all { f -> detectTrack(f.point(), saved, directory).samePlace(found) }
            }
        }
        val crossed = near.filter { c ->
            fixes.all(c::near) && fixes.zipWithNext().any { (a, b) -> c.crossesStart(a, b) }
        }
        if (crossed.size > 1) shared = crossed
        return crossed.singleOrNull()?.at(fixes.last())
    }

    /** Layouts sharing their start need a separate sector or finish. Never break ties by list order. */
    private fun distinguish(): TrackDetection? {
        val a = fixes[fixes.lastIndex - 1]
        val b = fixes.last()
        val matches = shared.filter { it.crossesOtherLine(a, b) }
        if (matches.isNotEmpty()) shared = matches
        return matches.singleOrNull()?.at(b)
    }

    private class Candidate(private val track: Track) {
        private val frame = LocalFrame(track.center)
        private val start = Gate(requireNotNull(track.startFinish), frame)
        private val others = (track.sectorLines + listOfNotNull(track.finish)).map { Gate(it, frame) }

        fun near(fix: Fix) = distanceMeters(track.center, fix.point()) <= track.radiusMeters
        fun at(fix: Fix) = TrackDetection.Saved(track, distanceMeters(track.center, fix.point()))
        fun crossesStart(a: Fix, b: Fix) = start.crossed(a, b)
        fun crossesOtherLine(a: Fix, b: Fix) = others.any { it.crossed(a, b) }

        private fun Gate.crossed(a: Fix, b: Fix) =
            crossing(frame.toXy(a.lat, a.lon), a.tMicros, frame.toXy(b.lat, b.lon), b.tMicros) != null
    }

    private companion object {
        const val RequiredFixes = 3
        const val MaxApproachFixes = 8_192
        const val MaxStepMicros = 2_000_000L
        // Reject jumps across the start line even at a generous 432 km/h with 15 m of GPS scatter.
        const val MaxMetersPerMicro = 0.00012
        const val PositionSlackMeters = 15.0
    }
}

private fun Fix.point() = GeoPoint(lat, lon)

private fun TrackDetection.samePlace(other: TrackDetection): Boolean = when (this) {
    is TrackDetection.Saved -> other is TrackDetection.Saved && track.id == other.track.id
    is TrackDetection.Directory -> other is TrackDetection.Directory && circuit.id == other.circuit.id
    TrackDetection.Unknown -> other == this
}
