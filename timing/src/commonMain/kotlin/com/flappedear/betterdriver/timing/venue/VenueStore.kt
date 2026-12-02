package com.flappedear.betterdriver.timing.venue

import com.flappedear.betterdriver.io.CoreFiles
import com.flappedear.betterdriver.io.IOException
import com.flappedear.betterdriver.io.filesEndingWith
import com.flappedear.betterdriver.io.withFolderLock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The venue packages on this device, one JSON file each in [dir] (FBBD-511), kept the way
 * [com.flappedear.betterdriver.timing.track.TrackStore] keeps tracks: a write goes to a temporary file
 * of its own that is synced and then renamed over the old one, under the folder's lock, so a crash
 * leaves either the old or the new venue and two writers never share a file.
 *
 * A file that is not a venue of exactly this build's format and version reads as missing and is left
 * where it is: a venue package can always be made again from its sources, so nothing is moved aside.
 * Blocking; call it off the main thread.
 */
class VenueStore(private val dir: String) {

    /** Every readable venue, by name. */
    fun all(): List<VenuePackage> =
        CoreFiles.filesEndingWith(dir, Suffix).mapNotNull { read(CoreFiles.join(dir, it)) }
            .sortedBy { it.name.lowercase() }

    /** The venue [id], or null when there is none that this build reads. Never throws. */
    fun get(id: String): VenuePackage? = if (isVenueId(id)) read(fileFor(id)) else null

    /** Saves [venue], replacing any venue with the same id. */
    fun save(venue: VenuePackage) {
        withFolderLock(dir) { writeAtomically(fileFor(venue.id), VenueJson.encode(venue)) }
    }

    /** Deletes the venue; false when there was none. */
    fun delete(id: String): Boolean =
        isVenueId(id) && CoreFiles.isDirectory(dir) && withFolderLock(dir) { CoreFiles.delete(fileFor(id)) }

    private fun fileFor(id: String): String {
        require(isVenueId(id)) { "bad venue id: $id" }
        return CoreFiles.join(dir, id + Suffix)
    }

    private fun read(file: String): VenuePackage? = try {
        if (CoreFiles.isFile(file)) {
            VenueJson.decodeOrNull(CoreFiles.readText(file))?.takeIf { CoreFiles.join(dir, it.id + Suffix) == file }
        } else {
            null
        }
    } catch (_: IOException) {
        null
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun writeAtomically(target: String, text: String) {
        val tmp = "$target.${Uuid.random()}$TmpSuffix"
        try {
            CoreFiles.writeTextAtomically(tmp, text)
            if (!CoreFiles.move(tmp, target)) throw IOException("cannot rename $tmp to $target")
        } finally {
            CoreFiles.delete(tmp)
        }
    }

    private companion object {
        const val Suffix = ".venue.json"
        const val TmpSuffix = ".tmp"
    }
}
