package com.flappedear.betterdriver.analysis.summary

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.line.lineHistory
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.store.StoredSession
import com.flappedear.betterdriver.timing.track.Track

/**
 * The earlier sessions at a track, newest first, and the session before in full. [limited] is true
 * when older sessions were not read, so one of them could still hold a quicker lap.
 */
class EarlierSessions(val sessions: List<EarlierSession>, val previous: PreviousLaps?, val limited: Boolean)

/**
 * The sessions of [stored] (newest first) recorded at [track] before session [id] (started at
 * [startUtcMillis]), with their laps against the track's current start/finish line; the session
 * before keeps its samples for its corner and straight times (FBBD-122, FBBD-377). Android and iOS
 * read them the same way: a session that names another saved track is skipped without reading its
 * samples; one that cannot be read is left out and handed to [onError]. [read] reads a stored
 * session, with or without its samples; [label] names a session by its start.
 */
@Suppress("LongParameterList")
fun readEarlierSessions(
    stored: List<StoredSession>,
    id: String,
    startUtcMillis: Long,
    track: Track,
    saved: List<Track>,
    read: (StoredSession, Boolean) -> SessionData,
    label: (Long) -> String,
    onError: (StoredSession, Exception) -> Unit = { _, _ -> },
): EarlierSessions {
    var previous: PreviousLaps? = null
    val before = stored.filter { it.id == id || it.info.startUtcMillis < startUtcMillis }
    val history = lineHistory(before, id, track, saved, read, label, onError)
    val sessions = history.map { line ->
        if (previous == null && line.laps.fastestLapIndex != null) previous = PreviousLaps(line.session, line.laps)
        EarlierSession(line.label, line.laps.copy(lapTraces = emptyList()))
    }.toList()
    return EarlierSessions(sessions, previous, limited = false)
}

/**
 * The session of [analysis] against [earlier], as the summary shows it on Android and iOS
 * (FBBD-122, FBBD-175): with each corner's and straight's typical time against the session before.
 */
fun progressAgainst(analysis: SessionAnalysis, earlier: EarlierSessions): SessionProgress =
    summarizeProgress(analysis.laps, earlier.sessions).copy(
        changes = earlier.previous?.let { segmentChanges(analysis, it) }.orEmpty(),
        earlierLimited = earlier.limited,
    )
