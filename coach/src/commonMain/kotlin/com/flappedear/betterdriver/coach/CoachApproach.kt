package com.flappedear.betterdriver.coach

/**
 * SessionTiming confirms a saved track only after three fixes and a crossing (FBBD-549).
 * Retain the previous two positions until then, so the coach's own lap timer sees that crossing too.
 * No fix is sent while the track is uncertain. This runs on the recorder's listener thread.
 */
class CoachApproach {
    private val recent = ArrayDeque<CoachFix>()

    fun waitForTrack(fix: CoachFix?) {
        if (fix == null || fix.tMicros <= (recent.lastOrNull()?.tMicros ?: -1L)) return
        recent.addLast(fix)
        if (recent.size > PreviousFixes) recent.removeFirst()
    }

    /** Called once on confirmation. The current fix follows these in the usual way. */
    fun confirmed(): List<CoachFix> = recent.toList().also { recent.clear() }

    private companion object {
        const val PreviousFixes = 2
    }
}
