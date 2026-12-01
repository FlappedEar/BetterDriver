package com.flappedear.betterdriver.feature.analysis

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flappedear.betterdriver.core.ui.TrackTheme
import com.flappedear.betterdriver.core.ui.component.TrackLabel

/** The exercise result card, for tests. */
const val ExerciseResultTag = "exercise-result"

/** The exercise pick card, for tests. */
const val ExercisePickTag = "exercise-pick"

/** One answer chip of the result card's question, for tests: this prefix and the answer's id. */
const val ExerciseAnswerTagPrefix = "exercise-answer-"

/** One proposal row of the pick card, for tests: this prefix and the exercise's id. */
const val ExerciseOptionTagPrefix = "exercise-option-"

/** The pick card's Skip, for tests. */
const val ExerciseSkipTag = "exercise-skip"

/**
 * The learning coach's cards, pinned first on the Summary (FBBD-418, FBBD-419): what came of this
 * session's exercise (UI-325 A), the question's answers in its card (UI-326 A), then the exercises for
 * the next session, one line each (UI-323 B, UI-324 B). [onPick] gets an exercise's id, or null to
 * skip; [onAnswer] an answer's id, or null to clear it.
 */
@Composable
internal fun ExerciseCards(
    cards: ExerciseCardsUi,
    onPick: (ExercisePickUi, String?) -> Unit,
    onAnswer: (ExerciseResultUi, String?) -> Unit,
    modifier: Modifier,
) {
    cards.result?.let { ResultCard(it, onAnswer, modifier) }
    cards.pick?.let { PickCard(it, onPick, modifier) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultCard(r: ExerciseResultUi, onAnswer: (ExerciseResultUi, String?) -> Unit, modifier: Modifier) {
    val c = TrackTheme.colors
    val color = when {
        r.faster -> c.gain
        r.notDone -> c.warning
        else -> c.textDim
    }
    Card(modifier.testTag(ExerciseResultTag)) {
        TrackLabel(r.heading, color = color)
        Text(r.text, color = c.text, style = MaterialTheme.typography.bodyMedium)
        r.question?.let { q ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(q, color = c.text, fontWeight = FontWeight.SemiBold)
                Dim("  optional")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.answers.forEach { a ->
                    val on = a.id == r.answer
                    FilterChip(
                        selected = on,
                        // Tapping the given answer again takes it back: unanswered counts as unknown.
                        onClick = { onAnswer(r, if (on) null else a.id) },
                        label = { Text(a.words) },
                        modifier = Modifier.testTag(ExerciseAnswerTagPrefix + a.id),
                    )
                }
            }
        }
    }
}

@Composable
private fun PickCard(p: ExercisePickUi, onPick: (ExercisePickUi, String?) -> Unit, modifier: Modifier) {
    val c = TrackTheme.colors
    Card(modifier.testTag(ExercisePickTag)) {
        TrackLabel(ExercisePickTitle, color = c.warning)
        Dim(ExercisePickHint)
        p.options.forEach { o ->
            val on = o.id == p.pickedId
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .selectable(selected = on, role = Role.RadioButton) { onPick(p, o.id) }
                    .testTag(ExerciseOptionTagPrefix + o.id),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = on, onClick = null)
                Column(Modifier.weight(1f)) {
                    Text(o.title, color = c.text, fontWeight = FontWeight.SemiBold)
                    Dim(o.line)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onPick(p, null) }, Modifier.testTag(ExerciseSkipTag)) { Text(ExerciseSkipWords) }
            Dim(if (p.skipped) ExerciseSkippedHint else ExerciseSkipHint)
        }
    }
}
