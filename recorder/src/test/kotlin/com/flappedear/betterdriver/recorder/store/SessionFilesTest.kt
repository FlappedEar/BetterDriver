package com.flappedear.betterdriver.recorder.store

import java.nio.file.Files
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SessionFilesTest {
    /** The import writes a session's metadata twice; on Windows a rename never replaced the first (FBBD-493). */
    @Test
    fun `a file written atomically is replaced by the next write`() {
        val dir = Files.createTempDirectory("session-files").toFile()
        try {
            val target = dir.resolve(SessionFiles.META)
            SessionFiles.writeAtomically(target, Properties().apply { setProperty("name", "first") })
            SessionFiles.writeAtomically(target, Properties().apply { setProperty("name", "second") })
            val read = Properties().apply { target.inputStream().use(::load) }
            assertEquals("second", read.getProperty("name"))
            assertFalse(dir.resolve(SessionFiles.META + ".tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
