package com.flappedear.betterdriver.gopro

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One owner per process, driven by the recorder's session binding. Screen clients never participate.
 * A new START waits for the previous STOP so a delayed shutter command cannot end the next drive.
 */
class GoProSessionOwner(
    private val scope: CoroutineScope,
    private val begin: (String, Long, Long) -> Unit,
    private val end: suspend () -> Unit,
) {
    private val gate = Mutex()
    private var session: String? = null
    private var finished: String? = null

    fun start(id: String, utc: Long, nanos: Long): Job = scope.launch {
        gate.withLock {
            if (session == id || finished == id) return@withLock
            session?.let { finish(it) }
            session = id
            begin(id, utc, nanos)
        }
    }

    fun stop(id: String): Job = scope.launch {
        gate.withLock {
            if (id == session) finish(id)
        }
    }

    private suspend fun finish(id: String) {
        finished = id
        session = null
        end()
    }
}
