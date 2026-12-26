package com.flappedear.betterdriver.recorder.video

/**
 * One per recording, including a sticky restart. The clock starts with telemetry, before
 * CameraService can report. Only positive media time confirms the first recorded frame.
 * Read on each live snapshot, so reconnecting after the deadline warns immediately.
 */
class PhoneVideoStart {
    private var expected = false
    private var waitingSince: Long? = null
    private var current: String? = null
    private var lastFile: String? = null
    var reported: Pair<String, Boolean>? = null

    fun expect() {
        expected = true
        waitingSince = 0L
    }

    fun started(file: String, nowMicros: Long) {
        if (!expected || file == current || file == lastFile) return
        current = file
        if (waitingSince == null) waitingSince = nowMicros
    }

    fun synced(file: String, mediaMicros: Long) {
        if (mediaMicros <= 0 || file == lastFile) return
        if (current == null || file == current) {
            current = file
            waitingSince = null
        }
    }

    fun stopped(file: String, reason: String, nowMicros: Long) {
        if (!expected || file != current) return
        current = null
        lastFile = file
        waitingSince = if (reason in setOf("user", "thermal", "storage")) null else nowMicros
    }

    fun status(nowMicros: Long): Pair<String, Boolean>? {
        val since = waitingSince ?: return reported
        val text = reported?.first
        return when {
            PhoneVideoAlert.detail(text) != null || text?.startsWith("Stopped") == true -> reported
            nowMicros - since >= FirstFrameMicros -> PhoneVideoAlert.STATUS_NO_FRAMES to false
            else -> "Starting camera" to false
        }
    }

    companion object {
        const val FirstFrameMicros = 15_000_000L
    }
}
