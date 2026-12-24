package com.flappedear.betterdriver.smoke

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.flappedear.betterdriver.debug.DebugLogShare
import com.flappedear.betterdriver.feature.track.editor.MapKeyFile
import com.flappedear.betterdriver.recorder.log.DebugLog
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Settings › Diagnostics › Share log as Arek sends it after a drive (FBBD-146, FBBD-396): the zip
 * holds the device line, the continuous log with the line just written, and the app's logcat.
 */
@RunWith(AndroidJUnit4::class)
class LogShareSmokeTest {
    /** A disposable Keystore alias and synthetic values. No tile request leaves the emulator. */
    @Test
    fun mapKeysMigrateChangeAndClearOutsideTheSharedLog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "$id.key")
        val encrypted = file.resolveSibling(file.name + ".gcm")
        val old = "fake-old-$id"
        val new = "fake-new-$id"
        val keys = MapKeyFile(file)
        try {
            file.writeText(old)
            assertEquals(old, keys.read())
            assertFalse(file.exists())
            assertFalse(old in encrypted.readBytes().decodeToString())
            keys.write(new)
            assertEquals(new, MapKeyFile(file).read())
            assertFalse(new in encrypted.readBytes().decodeToString())
            ZipFile(DebugLogShare.prepare(context)).use { zip ->
                for (entry in zip.entries()) {
                    val text = zip.getInputStream(entry).use { it.readBytes().decodeToString() }
                    assertFalse(old in text || new in text)
                }
            }
            // An interrupted migration may leave both files.
            file.writeText(old)
            keys.write("")
            assertNull(MapKeyFile(file).read())
            assertFalse(encrypted.exists() || file.exists())
        } finally {
            file.delete()
            encrypted.delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("BetterDriver.map." + file.name)
        }
    }

    @Test
    fun theSharedZipHoldsTheLogJustWritten() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val marker = "log share smoke ${System.nanoTime()}"
        DebugLog.i("LogShareSmoke", marker)
        val zip = DebugLogShare.prepare(context)
        ZipFile(zip).use { z ->
            val names = z.entries().toList().map { it.name }
            assertTrue("no device.txt in $names", "device.txt" in names)
            assertTrue("no logcat.txt in $names", "logcat.txt" in names)
            val logs = names.filter { it.endsWith(".log") }
            assertTrue("no log in $names", logs.isNotEmpty())
            val text = logs.joinToString("\n") { name ->
                z.getInputStream(z.getEntry(name)).use { it.readBytes().decodeToString() }
            }
            assertTrue("the line just written is not in the log", marker in text)
            val device = z.getInputStream(z.getEntry("device.txt")).use { it.readBytes().decodeToString() }
            assertTrue("device.txt is empty", device.isNotBlank())
        }
    }
}
