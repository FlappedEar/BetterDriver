package com.flappedear.betterdriver.recorder.video

import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * One marker per camera run, visible to the UI process before the first file can open. It stays
 * across segment boundaries and never travels in a bundle. A timeout does not clear it (FBBD-555).
 */
class PhoneVideoExport private constructor(private val pending: File) {
    fun ready() {
        if (!pending.delete() && pending.exists()) throw IOException("Could not clear the video marker")
    }

    companion object {
        private const val Prefix = ".phone-"
        private const val Suffix = ".part"
        private const val WaitMs = 60_000L
        private const val PollMs = 100L

        fun begin(videoDir: File): PhoneVideoExport {
            val marker = File(videoDir, Prefix + UUID.randomUUID() + Suffix)
            if (!marker.createNewFile()) throw IOException("Could not mark the video as pending")
            return PhoneVideoExport(marker)
        }

        /** Call on the transfer worker before opening a destination, including a user-picked URI. */
        fun awaitReady(sessionDir: File, timeoutMs: Long = WaitMs) {
            val video = File(sessionDir, VideoFiles.DIR)
            val started = System.nanoTime()
            while (video.isDirectory && pending(video)) {
                val left = timeoutMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                if (left <= 0) throw IOException("The phone video or its index is not ready. Try again later.")
                try {
                    Thread.sleep(minOf(PollMs, left))
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Interrupted while waiting for the phone video.", e)
                }
            }
        }

        private fun pending(video: File): Boolean {
            val names = video.list() ?: throw IOException("Could not check the video folder")
            return names.any { it.startsWith(Prefix) && it.endsWith(Suffix) }
        }
    }
}
