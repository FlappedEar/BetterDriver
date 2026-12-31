package com.flappedear.betterdriver.analysis.line

/** Keep the previous bound only for raw RPM and acceleration samples used to fit a gearbox. */
internal const val GearHistorySessions = 20

/**
 * Fold older drives into one summary. The best two passes of a union must be among the best two of
 * its parts. Keep the actual passes (including session ids), road envelope, lap and session counts.
 */
internal fun SessionLines.combineLines(other: SessionLines): SessionLines = SessionLines(
    fastest = fastest.indices.map { k ->
        (fastest[k] + other.fastest[k]).sortedBy { it.seconds }.take(ConfirmingPasses)
    },
    road = road.indices.map { k -> road[k].combine(other.road[k]) },
    reference = null,
    laps = laps + other.laps,
    apexes = List(fastest.size) { emptyList() },
    sessions = sessions + other.sessions,
)

private fun RoadSpread.combine(other: RoadSpread): RoadSpread {
    val result = RoadSpread(left.copyOf(), right.copyOf(), count.copyOf())
    for (i in count.indices) {
        if (other.count[i] == 0) continue
        if (count[i] == 0 || other.left[i] > left[i]) result.left[i] = other.left[i]
        if (count[i] == 0 || other.right[i] < right[i]) result.right[i] = other.right[i]
        result.count[i] += other.count[i]
    }
    return result
}
