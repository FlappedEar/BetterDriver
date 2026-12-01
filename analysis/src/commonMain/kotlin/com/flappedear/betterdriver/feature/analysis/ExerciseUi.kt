package com.flappedear.betterdriver.feature.analysis

/** The pick card's words (UI-323 B), the same on both apps. */
const val ExercisePickTitle = "Exercise for the next session"
const val ExercisePickHint = "Pick one. The coach then says only this corner."
const val ExerciseSkipWords = "Skip"
const val ExerciseSkipHint = "Skip = coach as today"
const val ExerciseSkippedHint = "Skipped: the coach works as today."

/**
 * The learning coach's cards on a session's Summary (FBBD-418, FBBD-419), pinned on top: what came
 * of the exercise worked on in this session ([result], UI-325 A) and the exercises proposed for the
 * next one ([pick], UI-323 B). Never on Drive. The same on Android, iPhone and iPad.
 */
data class ExerciseCardsUi(val result: ExerciseResultUi? = null, val pick: ExercisePickUi? = null) {
    val empty: Boolean get() = result == null && pick == null
}

/** One exercise on the pick card, one line each (UI-324 B): "T9 · Brake to throttle", "1.1 s → 0.7 s or less". */
data class ExerciseOptionUi(val id: String, val title: String, val line: String)

/**
 * The exercises proposed after session [sessionId] at [trackId] (UI-323 B): pick one, or skip.
 * [pickedId] is the one picked; [skipped] when the driver skipped. Shown only on the track's latest
 * session with proposals, as only that pick reaches the coach.
 */
data class ExercisePickUi(
    val trackId: String,
    val sessionId: String,
    val options: List<ExerciseOptionUi>,
    val pickedId: String? = null,
    val skipped: Boolean = false,
)

/** One answer to the optional question (UI-326 A): its stored [id] and its [words]. */
data class ExerciseAnswerUi(val id: String, val words: String)

/**
 * What came of the exercise picked after session [sourceSessionId] at [trackId] (UI-325 A), in the
 * session it was driven in. [outcome] is the shared core's outcome; [heading] says it in words,
 * [text] what was measured, never a cause. With [question], the optional question's [answers] in
 * the card (UI-326 A), [answer] the one given; null while unanswered.
 */
data class ExerciseResultUi(
    val trackId: String,
    val sourceSessionId: String,
    val outcome: String,
    val heading: String,
    val text: String,
    val question: String? = null,
    val answers: List<ExerciseAnswerUi> = emptyList(),
    val answer: String? = null,
    /** The outcome is done and faster, for its colour. */
    val faster: Boolean = false,
    /** The gap stayed, for its colour. */
    val notDone: Boolean = false,
)
