package com.flappedear.betterdriver.coach

import kotlin.math.abs

/** One time of a corner cue in words, and its [tone]: green or red only by the time itself (FBBD-530). */
data class CueTime(val text: String, val tone: CueVerdictTone)

/**
 * The corner's time after the cue (FBBD-530), each against what it names: the pass the cue was said
 * from ("before the cue"), then the cue's target. Closer than [MinLossMicros] is no gain or loss. Empty
 * without a pass after the cue. Seconds under the same rule as [outcome]'s numbers, and against the
 * target only where that comparison can be trusted.
 */
fun ReviewedCue.times(): List<CueTime> {
    val words = ReviewWords.of(cue.language)
    val precise = cue.confidence.precise && result?.confidence?.precise == true
    fun time(gain: Long?, than: String, exact: Boolean): CueTime? {
        val seconds = gain?.let { abs(it) / MicrosPerSecond }?.takeIf { exact }
        return when (TimeVerdict.of(gain)) {
            TimeVerdict.NoData -> null
            TimeVerdict.Faster -> CueTime(words.corner(true, seconds, than), CueVerdictTone.Gain)
            TimeVerdict.Slower -> CueTime(words.corner(false, seconds, than), CueVerdictTone.Loss)
            TimeVerdict.Level -> CueTime(words.level(MinLossMicros / MicrosPerSecond, than), CueVerdictTone.Plain)
        }
    }
    return listOfNotNull(
        time(gainMicros, words.beforeCue, precise),
        time(toTargetMicros, words.target(cue.source), precise && comparable),
    )
}

/**
 * Whether the problem the cue named was still there on the next pass (FBBD-532), so whether the advice
 * is still needed; null where it cannot be told, and in a session from before it was logged.
 */
fun ReviewedCue.problemText(): String? {
    val words = ReviewWords.of(cue.language)
    return when (result?.problem) {
        Problem.Gone -> if (beatTarget == true && move == Move.NotDone) words.ownWay else words.problemGone
        Problem.Present -> words.problemPresent
        Problem.NoData, null -> null
    }
}

private const val MicrosPerSecond = 1_000_000.0
