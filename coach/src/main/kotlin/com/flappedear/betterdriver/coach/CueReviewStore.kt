package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.timing.track.Track
import java.io.IOException

/**
 * The review of session [id] in [store]. Only its events are read, so an hour at 25 Hz is not
 * held in memory for them; a missing or damaged session has no cues, never a crash. Run it off
 * the main thread.
 */
@Suppress("TooGenericExceptionCaught") // As the session list's cue counts (CoachedSessions).
fun CueReview.Companion.read(store: SessionStore, id: String): CueReview = try {
    CueReview.of(store.read(store.dir(id), samples = false).events)
} catch (_: IOException) {
    CueReview(emptyList(), 0)
} catch (_: RuntimeException) {
    CueReview(emptyList(), 0)
}

/**
 * [read], with the time between the pedals measured for its brake-to-throttle cues (FBBD-556), at one of
 * [tracks]: only a session with such a cue is read with its samples and analysed.
 */
fun CueReview.Companion.read(store: SessionStore, id: String, tracks: () -> List<Track>): CueReview =
    read(store, id).measured(id, tracks) { store.read(store.dir(id)) }
