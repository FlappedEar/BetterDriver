package com.flappedear.betterdriver.analysis.capability

import com.flappedear.betterdriver.analysis.coaching.checkedId
import com.flappedear.betterdriver.analysis.coaching.writeAtomically
import com.flappedear.betterdriver.io.CoreFiles
import com.flappedear.betterdriver.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The capability books (FBBD-512), one `<car id>.json` in [dir] per car. Writes are synced and
 * renamed into place, as the line plans are (LinePlanStore). A file that cannot be read, or that
 * is of another format or version in the book or in any of its models, counts as none: the next
 * sessions build it again, and nothing is ever planned with limits read wrongly.
 */
class CapabilityStore(private val dir: String) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** The book of [carId], or null without a readable one. */
    fun get(carId: String): CapabilityBook? = read(fileFor(carId))?.takeIf { it.carId == carId }

    /** Saves [book] as its car's unless the same is saved already; returns whether it wrote. */
    fun save(book: CapabilityBook): Boolean {
        val f = fileFor(book.carId)
        if (read(f) == book) return false
        writeAtomically(f, json.encodeToString(CapabilityBook.serializer(), book))
        return true
    }

    /** Deletes the book of [carId]; returns whether none is left. */
    fun delete(carId: String): Boolean = fileFor(carId).let { !CoreFiles.exists(it) || CoreFiles.delete(it) }

    @Suppress("SwallowedException") // A file that cannot be read is no book; the next session writes it again.
    private fun read(f: String): CapabilityBook? {
        if (!CoreFiles.isFile(f)) return null
        return try {
            json.decodeFromString(CapabilityBook.serializer(), CoreFiles.readText(f)).takeIf(::current)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    /** Whether [book] and every model in it are of the format and version this code writes. */
    private fun current(book: CapabilityBook): Boolean =
        book.format == CapabilityBook.Format && book.version == CapabilityBook.Version &&
            book.models.all { it.format == CapabilityModel.Format && it.version == CapabilityModel.Version }

    private fun fileFor(carId: String) = CoreFiles.join(dir, checkedId(carId) + Suffix)

    private companion object {
        const val Suffix = ".json"
    }
}
