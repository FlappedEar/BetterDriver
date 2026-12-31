package com.flappedear.betterdriver.camera

import com.flappedear.betterdriver.recorder.log.DebugLog
import com.flappedear.betterdriver.recorder.video.PhoneVideoExport
import com.flappedear.betterdriver.video.VideoIndex
import com.flappedear.betterdriver.video.VideoSourceKind
import com.flappedear.betterdriver.video.mp4.Mp4Reader
import java.io.IOException
import java.util.concurrent.Executor

/**
 * FBBD-555. The camera main thread tracks the result of every segment. A wide handover and the
 * muxer close arrive independently, in either order. The final check runs behind all index writes
 * on the indexer's single worker, including a write that outlasted the stop report's timeout.
 */
internal class CameraExport(private val index: VideoIndex, private val io: Executor) {
    private var pending: PhoneVideoExport? = null
    private val expected = mutableMapOf<String, Long?>()
    private val closing = mutableSetOf<String>()
    private val closedEarly = mutableSetOf<String>()
    private var onIdle: (() -> Unit)? = null
    private var stopping = false

    fun begin() {
        pending = PhoneVideoExport.begin(index.videoDir)
    }

    fun started(file: String) {
        expected[file] = null
    }

    fun finished(file: String, duration: Long?) {
        if (file in expected) expected[file] = duration
    }

    fun lost(file: String) {
        expected.remove(file)
    }

    fun handedOver(file: String) {
        if (!closedEarly.remove(file)) closing += file
    }

    fun closed(file: String) {
        if (!closing.remove(file)) closedEarly += file
        checkIdle()
    }

    fun stop(done: () -> Unit) {
        if (stopping) return
        stopping = true
        onIdle = done
        checkIdle()
    }

    private fun checkIdle() {
        val done = onIdle ?: return
        if (closing.isNotEmpty()) return
        onIdle = null
        val clips = expected.toMap()
        io.execute {
            try {
                if (complete(clips)) pending?.ready() else DebugLog.w("ClipIndexer", "video or index incomplete")
            } catch (e: IOException) {
                DebugLog.w("ClipIndexer", "video not ready to send", e)
            } finally {
                done()
            }
        }
    }

    private fun complete(expected: Map<String, Long?>): Boolean {
        val files = index.videoDir.listFiles() ?: return false
        val movies = files.filter { it.name.startsWith("phone_") && it.extension.equals("mp4", ignoreCase = true) }
        val indexed = index.clips().filter { it.kind == VideoSourceKind.PHONE }
            .associate { it.fileName to it.durationUs }
        return indexed == expected && expected.values.all { it != null && it > 0 } &&
            movies.map { it.name }.toSet() == expected.keys && movies.all(Mp4Reader::isComplete)
    }
}
