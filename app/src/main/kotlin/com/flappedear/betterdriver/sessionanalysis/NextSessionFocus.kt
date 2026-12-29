package com.flappedear.betterdriver.sessionanalysis

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.focus.nextSessionPlan
import com.flappedear.betterdriver.analysis.coaching.CoachedExercise
import com.flappedear.betterdriver.analysis.learning.sessionLearning
import com.flappedear.betterdriver.coach.CornerPick
import com.flappedear.betterdriver.coach.SessionFocusStore
import com.flappedear.betterdriver.coach.Verbosity
import com.flappedear.betterdriver.coach.coaches
import com.flappedear.betterdriver.coach.answerExercise as keepAnswer
import com.flappedear.betterdriver.coach.exerciseCards
import com.flappedear.betterdriver.coach.focusRecord
import com.flappedear.betterdriver.coach.keepExerciseOutcome
import com.flappedear.betterdriver.coach.resultLine
import com.flappedear.betterdriver.feature.analysis.AnalysisState
import com.flappedear.betterdriver.feature.analysis.ExerciseCardsUi
import com.flappedear.betterdriver.feature.analysis.ExercisePickUi
import com.flappedear.betterdriver.feature.analysis.ExerciseResultUi
import com.flappedear.betterdriver.recorder.log.DebugLog
import com.flappedear.betterdriver.sharing.AppDataGate
import com.flappedear.betterdriver.timing.track.Track
import java.io.IOException

/**
 * Keeps what session [sessionId] at [trackId] recommends working on next (FBBD-20), from its
 * [analysis], for the coach of the next session at the track and for the coaching history.
 * [corners] are the coach picks of the analysis's corners. [epoch] is the app data's restore epoch
 * taken before the session was read. Written only when it changed; a failure is logged, never shown.
 */
@Suppress("LongParameterList") // The analysed session, as the analysis screen has it.
internal fun keepSessionFocus(
    store: SessionFocusStore,
    epoch: Long,
    track: Track,
    sessionId: String,
    startUtcMillis: Long,
    analysis: SessionAnalysis,
    corners: Map<String, CornerPick>,
    exercise: CoachedExercise? = null,
) {
    val trackId = track.id
    // Read from the session before or during a restore ([epoch] taken before it was read), the
    // record is not written: the restored data wins (FBBD-156).
    // With the brake-to-throttle gaps (FBBD-417), the record proposes the next session's exercises (FBBD-418),
    // leaving out a gap explained after an earlier exercise at the track (FBBD-419).
    val learning = sessionLearning(analysis)
    try {
        AppDataGate.writeIfCurrent(epoch) {
            val record = focusRecord(
                trackId, sessionId, startUtcMillis, nextSessionPlan(analysis), corners, learning,
                store.history(trackId),
            ).copy(trackRevision = track.revision, trackLayout = track.layout)
            if (store.save(record)) {
                DebugLog.i(Tag, "session focus of $sessionId: ${record.targets.joinToString { it.name }}")
            }
            // What came of the exercise worked on in this session, kept with the session it was picked after.
            keepExerciseOutcome(store, trackId, sessionId, exercise, learning)?.let { DebugLog.i(Tag, it.resultLine()) }
        }
    } catch (e: IOException) {
        DebugLog.w(Tag, "session focus of $sessionId not saved", e)
    }
}

private const val Tag = "SessionFocus"

/**
 * The learning coach's cards on session [sessionId]'s Summary at [trackId] (FBBD-418, FBBD-419), as the
 * shared core words them for both apps; null with none, or when the records cannot be read (logged).
 */
internal fun readExerciseCards(store: SessionFocusStore, trackId: String, sessionId: String): ExerciseCardsUi? = try {
    exerciseCards(trackId, store.history(trackId), sessionId)
} catch (e: IOException) {
    DebugLog.w(Tag, "exercise cards of $sessionId not read", e)
    null
}

/**
 * Keeps the exercise [id] picked on [pick]'s card for the next session at its track, or a skip when
 * null (UI-323 B), then the cards of session [sessionId] as they now read. Not written during a restore.
 */
internal fun pickExercise(
    store: SessionFocusStore,
    pick: ExercisePickUi,
    id: String?,
    sessionId: String,
    atUtcMillis: Long,
): ExerciseCardsUi? {
    try {
        AppDataGate.writeIfCurrent(AppDataGate.epoch) {
            store.pickExercise(pick.trackId, pick.sessionId, id, atUtcMillis)
            DebugLog.i(Tag, "exercise.pick session=${pick.sessionId} exercise=${id ?: "skip"}")
        }
    } catch (e: IOException) {
        DebugLog.w(Tag, "exercise pick of ${pick.sessionId} not saved", e)
    }
    return readExerciseCards(store, pick.trackId, sessionId)
}

/**
 * Keeps [answer] to [result]'s optional question, or none when null (UI-326 A): it only changes what
 * is proposed next. Returns the cards of session [sessionId] as they now read.
 */
internal fun answerExercise(
    store: SessionFocusStore,
    result: ExerciseResultUi,
    answer: String?,
    sessionId: String,
): ExerciseCardsUi? {
    try {
        AppDataGate.writeIfCurrent(AppDataGate.epoch) {
            keepAnswer(store, result.trackId, result.sourceSessionId, sessionId, answer)
            DebugLog.i(Tag, "exercise.answer session=${result.sourceSessionId} answer=${answer ?: "-"}")
        }
    } catch (e: IOException) {
        DebugLog.w(Tag, "exercise answer of ${result.sourceSessionId} not saved", e)
    }
    return readExerciseCards(store, result.trackId, sessionId)
}

/** [this] with the learning coach's [cards] pinned on the Summary (FBBD-418, FBBD-419). */
internal fun AnalysisState.withExercise(cards: ExerciseCardsUi?): AnalysisState =
    if (this is AnalysisState.Ready) AnalysisState.Ready(ui.copy(exercise = cards)) else this

/**
 * [this] saying whether the spoken coach will work on the next-session focus first (FBBD-20): only
 * at a [track] it coaches ([coaches]) and at [Verbosity.Focus]; Off and LapTimes say nothing about corners,
 * and Full speaks about every corner.
 */
internal fun AnalysisState.withCoachFocus(track: Track?, verbosity: Verbosity): AnalysisState {
    if (this !is AnalysisState.Ready) return this
    val first = track != null && coaches(track) && verbosity == Verbosity.Focus
    return AnalysisState.Ready(ui.copy(coachFocusFirst = first))
}
