package com.flappedear.betterdriver.coach

/**
 * Per live session. Losing a channel, coasting back or missing a lap cannot resolve a concern.
 * A clean, usable pass with wheel coverage at the same corner releases the hold.
 */
internal class StabilityGuard {
    private val pending = mutableSetOf<Int>()
    val active: Boolean get() = pending.isNotEmpty()

    fun observe(pass: CornerPass, cruising: Boolean) {
        if (pass.stabilityHold) {
            pending.add(pass.corner)
        } else if (pass.steering?.continuous == true && !cruising && passDoubts(pass).isEmpty()) {
            pending.remove(pass.corner)
        }
    }

    /** The only exceptions are existing steering relief and smoothing cues on a measured pass. */
    fun allows(corner: Int, last: CornerPass?, exercise: Boolean): Boolean =
        corner !in pending || (!exercise && last?.stabilityHold == true)
}
