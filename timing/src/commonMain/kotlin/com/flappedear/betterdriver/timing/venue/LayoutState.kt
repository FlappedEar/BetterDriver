package com.flappedear.betterdriver.timing.venue

/**
 * One GNSS position for the [LayoutMatcher] (FBBD-511), on the session clock. [speedMps] and
 * [accuracyMeters] (one sigma, horizontal) are null when the receiver does not report them.
 */
data class VenueFix(
    val tMicros: Long,
    val lat: Double,
    val lon: Double,
    val speedMps: Double? = null,
    val accuracyMeters: Double? = null,
)

/** How much the [LayoutMatcher] knows about the layout driven (FBBD-511). */
enum class LayoutStatus {
    /** The car is not on any corridor of the venue. */
    Off,

    /** More than one layout fits what was driven so far. */
    Undecided,

    /** A deciding stretch was driven and only one layout fits, but the lap has not come round yet. */
    Likely,

    /** The car drove the whole cycle and came back onto it: that cycle, that way round, is the layout. */
    Decided,
}

/**
 * Where the car is on the venue (FBBD-511): on [edge], [alongMeters] from its start, and
 * [lateralMeters] from the centre line, positive to the left of travel. The offset is the car's real
 * one; it is never moved onto the centre line. [outsideMeters] is how far the car is beyond the
 * surface's edge, 0 on the surface.
 */
data class LayoutPosition(
    val edge: DirectedEdge,
    val alongMeters: Double,
    val lateralMeters: Double,
    val outsideMeters: Double,
)

/** Why line advice is muted on a stretch (FBBD-511). */
enum class MuteReason {
    /** The car drove through an [UncertainZone] of kind [UncertainKind.PossibleChicane]. */
    PossibleChicane,

    /** The car drove through an [UncertainZone] of kind [UncertainKind.WidthUnknown]. */
    WidthUnknown,

    /** The car left the corridor sideways and came back onto it further on: the venue does not show what is there. */
    Detour,
}

/**
 * A stretch of corridor [corridorId], [fromMeters] to [toMeters] along it in the corridor's own order
 * ([VenueGraph.corridorMeters]), where line advice must not be given (FBBD-511).
 */
data class MutedZone(
    val corridorId: String,
    val fromMeters: Double,
    val toMeters: Double,
    val reason: MuteReason,
) {
    /** Whether the stretch [from]..[to] of the same corridor touches this zone. */
    fun overlaps(from: Double, to: Double): Boolean = from <= toMeters && to >= fromMeters
}

/**
 * What the [LayoutMatcher] knows after one fix (FBBD-511).
 *
 * [layout] is the decided layout when [status] is [LayoutStatus.Decided], the only one that still fits
 * when it is [LayoutStatus.Likely], and the last decided one, if any, while the car is
 * [LayoutStatus.Off]. [candidates] counts the layouts that still fit what was driven. [epoch] goes up
 * every time a decided layout is dropped, so anything worked out for a layout is void when the epoch it
 * was made in is not the current one; [changed] is true on the one fix where that happened.
 *
 * [position] is null while the car is off the venue. [lost] marks a fix that came after a gap in the
 * fixes: the position is found again, but nothing is known about the drive in between. [detour] is
 * true while the car is beside the corridor it is followed on. [mutedZones] are the stretches where
 * line advice must stay silent ([mutes]).
 */
data class LayoutState(
    val tMicros: Long,
    val status: LayoutStatus,
    val layout: VenueLayout?,
    val candidates: Int,
    val epoch: Int,
    val changed: Boolean,
    val position: LayoutPosition?,
    val lost: Boolean,
    val detour: Boolean,
    val mutedZones: List<MutedZone>,
) {
    /**
     * Whether line advice for the stretch [fromMeters]..[toMeters] of corridor [corridorId] (metres in
     * the corridor's own order, either way round) must be muted: only when it touches a muted zone, so
     * a doubtful chicane silences the advice there and nowhere else on the lap.
     */
    fun mutes(corridorId: String, fromMeters: Double, toMeters: Double): Boolean {
        val from = minOf(fromMeters, toMeters)
        val to = maxOf(fromMeters, toMeters)
        return mutedZones.any { it.corridorId == corridorId && it.overlaps(from, to) }
    }
}
