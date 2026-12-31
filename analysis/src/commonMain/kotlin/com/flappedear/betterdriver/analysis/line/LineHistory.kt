package com.flappedear.betterdriver.analysis.line

import com.flappedear.betterdriver.analysis.laps.deriveSourceLapSession
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.analysis.review.savedTrackId
import com.flappedear.betterdriver.analysis.review.trackFor
import com.flappedear.betterdriver.recorder.DriveSource
import com.flappedear.betterdriver.recorder.SessionInfo
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.store.SessionState
import com.flappedear.betterdriver.recorder.store.StoredSession
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackEvent

private const val BatchSize = 16
private const val SavedTrackFields = 5
private const val RevisionIndex = 3

private data class HistoryKey(
    val trackId: String,
    val layout: String,
    val revision: Int,
    val carId: String?,
    val source: DriveSource,
)

private fun Track.key(info: SessionInfo) = HistoryKey(id, layout, revision, info.carId, info.driveSource)

private fun SessionData.historyKey(track: Track, saved: Map<String, Track>): HistoryKey? {
    val named = savedTrackId(events)
    val candidate = if (named == null) track else saved[named]
    return candidate?.takeIf { recordedAt(it) }?.key(info)
}

/** A saved track event records "saved <id> rev <revision> <display name>". */
private fun SessionData.recordedAt(track: Track): Boolean {
    val named = savedTrackId(events) ?: return true // Resolve an unlabelled drive from its positions below.
    val words = events.first { it.kind == TrackEvent.KIND }.text.split(' ', limit = SavedTrackFields)
    val revision = words.getOrNull(RevisionIndex)?.toIntOrNull()
    return named == track.id && words.getOrNull(2) == "rev" && revision == track.revision
}

/**
 * Shared by both apps and the earlier-session summary. Index only a batch of headers at a time,
 * preserving store order. Never truncate the history. Read telemetry for one candidate at a time.
 * Recheck the full data as a session may have been replaced since the list was read.
 */
@Suppress("LongParameterList")
fun lineHistory(
    stored: List<StoredSession>,
    id: String,
    track: Track,
    saved: List<Track>,
    read: (StoredSession, Boolean) -> SessionData,
    label: (Long) -> String,
    onError: (StoredSession, Exception) -> Unit = { _, _ -> },
): Sequence<LineSession> = sequence {
    val current = stored.firstOrNull { it.id == id } ?: return@sequence
    val profile = current.info
    if (!profile.eligibleForReference) return@sequence
    val own = reading(current, onError) { read(current, false) } ?: return@sequence
    if (!own.recordedAt(track) || !profile.sharesReferenceWith(own.info)) return@sequence
    val expected = track.key(profile)
    val tracks = saved.associateBy { it.id }
    val others = stored.asSequence().filter {
        it.id != id && it.state != SessionState.RECORDING && profile.sharesReferenceWith(it.info)
    }
    for (batch in others.chunked(BatchSize)) {
        val index = batch.groupBy { s ->
            reading(s, onError) {
                read(s, false).historyKey(track, tracks)
            }
        }
        for (s in index[expected].orEmpty()) {
            val result = reading(s, onError) {
                val data = read(s, true)
                val resolved = trackFor(data, saved) ?: return@reading null
                if (resolved.key(data.info) != expected || !data.recordedAt(track)) return@reading null
                val session = telemetrySessionOf(data, track)
                LineSession(session, deriveSourceLapSession(session), label(s.info.startUtcMillis), s.id)
            }
            if (result != null) yield(result)
        }
    }
}

@Suppress("TooGenericExceptionCaught") // One unavailable drive must not hide the rest of the history.
private inline fun <T> reading(
    stored: StoredSession,
    onError: (StoredSession, Exception) -> Unit,
    block: () -> T?,
): T? = try {
    block()
} catch (e: Exception) {
    onError(stored, e)
    null
}
