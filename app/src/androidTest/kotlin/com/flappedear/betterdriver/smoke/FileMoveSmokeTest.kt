package com.flappedear.betterdriver.smoke

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.flappedear.betterdriver.recorder.SessionInfo
import com.flappedear.betterdriver.recorder.store.DeleteResult
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** FBBD-553: exercise the shared JVM move in an APK, including Android versions before API 34. */
@RunWith(AndroidJUnit4::class)
class FileMoveSmokeTest {
    @Test
    fun overwritesATrackAndDeletesASession() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val root = File(cache, "move-" + UUID.randomUUID())
        try {
            val dir = File(root, "tracks")
            val store = TrackStore(dir)
            val first = store.save(Track(id = "test", name = "First", center = GeoPoint(0.0, 0.0)))
            val updated = store.save(first.copy(name = "Updated"))
            assertTrue(updated.revision > first.revision)
            assertEquals(updated, TrackStore(dir).get(first.id))

            val sessions = SessionStore(File(root, "sessions"))
            val (id, folder) = sessions.createSession(SessionInfo(System.currentTimeMillis()))
            assertTrue(folder.isDirectory)
            assertEquals(DeleteResult.DELETED, sessions.delete(id))
            assertFalse(folder.exists())
            assertTrue(sessions.list().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
