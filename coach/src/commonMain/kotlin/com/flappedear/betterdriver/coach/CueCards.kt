package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.live.lapName

/** The colour of a word in the review: plain (dim), gain (green) or loss (red). */
enum class CueVerdictTone { Plain, Gain, Loss }

/**
 * One cue card of the coach review (FBBD-28, FBBD-99), in words, so Android and the iPhone show the
 * same: the [place] it was said ("Lap 5 · Turn 2"), on the right in [tone] whether it was done
 * ([verdict]), the cue's words in quotes, how far it could be trusted and what the next pass changed,
 * each null when there is none. The time is apart (FBBD-530): [times] against the pass before the cue
 * and against the target, each coloured by the time alone, so a cue done at a loss reads "Done" beside
 * a red time. [problem] says whether what the cue named was still there; null when not known.
 */
data class CueCard(
    val place: String,
    val verdict: String,
    val tone: CueVerdictTone,
    val quote: String,
    val confidence: String?,
    val outcome: String?,
    val times: List<CueTime> = emptyList(),
    val problem: String? = null,
)

/** This cue as its review card shows it: a corner cue is Done or Not done once the corner was driven again. */
fun ReviewedCue.card(): CueCard {
    val words = ReviewWords.of(cue.language)
    // Done or not is no gain or loss, so it has no colour: the times have (FBBD-530).
    val (verdict, tone) = when (cue.kind) {
        CueKind.LapTime -> words.lapTime to CueVerdictTone.Plain
        CueKind.Praise -> words.praise to CueVerdictTone.Gain
        else -> (move?.let(words::move) ?: words.noPass) to CueVerdictTone.Plain
    }
    val place = listOfNotNull(lapName(cue.lap), cue.heardTurn?.let { "Turn $it" }).joinToString(" · ")
    return CueCard(
        place, verdict, tone, "“${cue.text}”", cue.confidenceText(), outcome(), times(), problemText(),
    )
}

/** "1 cue not said (too late or no voice)", or for more "3 cues not said …"; null when every cue was said. */
val CueReview.notSaid: String?
    get() = when (problems) {
        0 -> null
        1 -> "1 cue not said (too late or no voice)"
        else -> "$problems cues not said (too late or no voice)"
    }
