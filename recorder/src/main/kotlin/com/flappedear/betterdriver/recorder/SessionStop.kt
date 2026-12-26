package com.flappedear.betterdriver.recorder

import com.flappedear.betterdriver.recorder.store.SessionState
import com.flappedear.betterdriver.recorder.store.SessionSummary

/** A STOP receipt belongs to a session, independent of the next START or the current screen.
 * Only the writer supplies a reason. No reason yet means the final write is still outstanding. */
data class SessionStop(val id: String, val reason: String? = null) {
    val saving: Boolean get() = reason == null

    /** Ignore snapshots already in flight from before the service received STOP. */
    fun update(runningId: String?, receipt: SessionStop?): SessionStop? = when {
        saving && runningId == id && receipt?.id != id -> this
        else -> receipt
    }

    companion object {
        /**
         * A failed final write cannot be trusted to write another file. The lack of a finished
         * marker and the recovery report already survive process death and belong to this ID.
         */
        fun notice(stop: SessionStop?, sessions: List<SessionSummary>, recovering: Boolean): String? {
            val partial = sessions.firstOrNull {
                it.state == SessionState.INTERRUPTED || it.state == SessionState.RECOVERED
            }
            return when {
                stop?.saving == true -> "Saving session ${stop.id}…"
                stop?.reason == RecordingStopText.ERROR && (recovering || sessions.any { it.id == stop.id }) ->
                    "Write failed. Session ${stop.id} may be incomplete. Only data written to disk is available."
                partial != null -> "Session ${partial.id} was interrupted. Only data written to disk is available."
                else -> null
            }
        }
    }
}
