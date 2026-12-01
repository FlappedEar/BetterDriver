package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.feature.analysis.ExerciseAnswerUi
import com.flappedear.betterdriver.feature.analysis.ExerciseCardsUi
import com.flappedear.betterdriver.feature.analysis.ExerciseOptionUi
import com.flappedear.betterdriver.feature.analysis.ExercisePickUi
import com.flappedear.betterdriver.feature.analysis.ExerciseResultUi
import com.flappedear.betterdriver.format.fixed

/**
 * The learning coach's cards on session [sessionId]'s Summary at [trackId] (FBBD-418, FBBD-419), from
 * the track's session focus records ([history], oldest first): the result of the exercise worked on in
 * this session, and the exercises proposed after it when it is the track's latest session with
 * proposals (only that pick reaches the coach, [SessionFocusStore.latestExercise]). Null with neither.
 * The same on Android and iOS.
 */
fun exerciseCards(trackId: String, history: List<SessionFocusRecord>, sessionId: String): ExerciseCardsUi? {
    val result = history.lastOrNull { it.exerciseOutcome?.drivenSessionId == sessionId }
        ?.let { resultUi(trackId, it) }
    val pick = history.lastOrNull { it.exercises.isNotEmpty() }?.takeIf { it.sessionId == sessionId }
        ?.let { r ->
            ExercisePickUi(
                trackId, sessionId, r.exercises.map(::optionUi),
                pickedId = r.exercise?.id, skipped = r.exercisePick != null && r.exercisePick.id == null,
            )
        }
    return ExerciseCardsUi(result, pick).takeUnless { it.empty }
}

/** One proposal in one line (UI-324 B): where and what, then the numbers. */
fun optionUi(e: ExerciseProposal): ExerciseOptionUi {
    val b = e.baseline
    val line = when {
        e.kind == ExerciseBrakeToThrottle && b.medianSeconds != null && b.targetSeconds != null ->
            "${fixed(b.medianSeconds, 1)} s → ${fixed(b.targetSeconds, 1)} s or less off both pedals"
        e.kind == ExerciseFocus && b.medianSeconds != null -> "${fixed(b.medianSeconds, 2)} s a lap there"
        else -> e.practise
    }
    val what = if (e.kind == ExerciseBrakeToThrottle) "Brake to throttle" else "Focus corner"
    return ExerciseOptionUi(e.id, "${e.where} · $what", line)
}

private fun resultUi(trackId: String, r: SessionFocusRecord): ExerciseResultUi {
    val o = requireNotNull(r.exerciseOutcome)
    val heading = when (o.outcome) {
        OutcomeDoneFaster -> "Done · faster"
        OutcomeDoneNoGain -> "Done · no quicker"
        OutcomeNotDone -> "Not done yet"
        else -> "Not enough data"
    }
    return ExerciseResultUi(
        trackId, r.sessionId, o.outcome, "Exercise · $heading", o.text,
        question = ExerciseQuestion.takeIf { o.asked },
        answers = if (o.asked) ExerciseAnswers.zip(ExerciseAnswerWords, ::ExerciseAnswerUi) else emptyList(),
        answer = o.answer,
        faster = o.outcome == OutcomeDoneFaster,
        notDone = o.outcome == OutcomeNotDone,
    )
}
