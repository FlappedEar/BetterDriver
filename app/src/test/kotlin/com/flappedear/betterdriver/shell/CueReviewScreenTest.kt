package com.flappedear.betterdriver.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import com.flappedear.betterdriver.coach.Advice
import com.flappedear.betterdriver.coach.CoachEvents
import com.flappedear.betterdriver.coach.CornerPass
import com.flappedear.betterdriver.coach.Cue
import com.flappedear.betterdriver.coach.CueKind
import com.flappedear.betterdriver.coach.CueReview
import com.flappedear.betterdriver.coach.Move
import com.flappedear.betterdriver.coach.PedalGap
import com.flappedear.betterdriver.coach.Problem
import com.flappedear.betterdriver.coach.ReviewedCue
import com.flappedear.betterdriver.core.ui.TrackTheme
import com.flappedear.betterdriver.core.ui.layout.HeightClass
import com.flappedear.betterdriver.core.ui.layout.LayoutSize
import com.flappedear.betterdriver.core.ui.layout.WidthClass
import com.flappedear.betterdriver.core.ui.testing.AppScreen
import com.flappedear.betterdriver.core.ui.testing.Devices
import com.flappedear.betterdriver.core.ui.testing.RegisterComponentActivity
import com.flappedear.betterdriver.recorder.Confidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The review's card says whether a cue was done apart from its time, and only the time is coloured
 * (FBBD-530): a cue done at a loss is "Done" with red times, one not done but quicker has green ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = Devices.PhonePortrait)
class CueReviewScreenTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComponentActivity()).around(compose)

    private val before = CornerPass(2, 4, 480.0, 560.0, 152.0, 86.4, 8_800_000)
    private val target = before.copy(brakeAt = 490.0, timeMicros = 8_500_000)
    private var gain = Color.Unspecified
    private var loss = Color.Unspecified

    private fun show(move: Move, gainMicros: Long, problem: Problem, layout: LayoutSize) {
        val cue = Cue(
            5, 0, 5, CueKind.Corner, "Turn 2, brake 10 metres later", 2, Advice.BrakeLater(10), before, target,
        )
        val after = before.copy(
            lap = 5,
            brakeAt = if (move == Move.Done) 487.0 else 480.0,
            timeMicros = before.timeMicros - gainMicros,
        )
        val result = CoachEvents.Result(
            5, after, move == Move.Done, gainMicros, Confidence.HIGH, move = move, problem = problem,
        )
        show(ReviewedCue(cue, result), layout)
    }

    private fun show(cue: ReviewedCue, layout: LayoutSize) {
        val review = CueReview(listOf(cue), problems = 0)
        compose.setContent {
            AppScreen {
                gain = TrackTheme.colors.gain
                loss = TrackTheme.colors.loss
                CueReviewScreen("Sat 11 Oct, 14:02", review, onBack = {}, layout = layout)
            }
        }
    }

    private fun colorOf(text: String): Color {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(text).fetchSemanticsNode("no \"$text\"")
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single().layoutInput.style.color
    }

    private fun doneAtALoss(layout: LayoutSize) {
        show(Move.Done, -200_000, Problem.Present, layout)
        assertTrue("the verdict has the time's colour", colorOf("Done") !in listOf(gain, loss))
        assertEquals(loss, colorOf("Corner 0.20 s slower than before the cue"))
        assertEquals(loss, colorOf("Corner 0.50 s slower than the target"))
        compose.onNodeWithText("Problem still there").assertExists()
        compose.onNodeWithText("1 cue · 1 of 1 done · 0 of 1 corners faster · 0 of 1 beat the target").assertExists()
    }

    @Test
    fun aCueDoneAtALossIsDoneWithRedTimes() = doneAtALoss(LayoutSize.Phone)

    @Test
    @Config(qualifiers = Devices.TabletLandscape)
    fun aCueDoneAtALossIsDoneWithRedTimesOnATablet() =
        doneAtALoss(LayoutSize(WidthClass.Expanded, HeightClass.Medium))

    /** Brake to throttle by its measured seconds, its verdict apart from a slower corner (FBBD-556). */
    private fun measuredPedals(layout: LayoutSize) {
        val cue = Cue(
            5, 0, 5, CueKind.Corner, "Turn 2, brake to throttle", 2, Advice.BrakeToThrottle(), before,
        )
        val after = before.copy(lap = 5, timeMicros = before.timeMicros + 200_000)
        val result = CoachEvents.Result(5, after, false, -200_000, Confidence.HIGH, move = Move.NoData)
        show(ReviewedCue(cue, result, pedals = PedalGap(120_000, 1_100_000)), layout)
        assertTrue("the verdict has the time's colour", colorOf("Done") !in listOf(gain, loss))
        compose.onNodeWithText("0.12 s between the pedals, 1.10 s before").assertExists()
        assertEquals(loss, colorOf("Corner 0.20 s slower than before the cue"))
        compose.onNodeWithText("1 cue · 1 of 1 done · 0 of 1 corners faster").assertExists()
    }

    @Test
    fun aMeasuredPedalGapIsSaidInSeconds() = measuredPedals(LayoutSize.Phone)

    @Test
    @Config(qualifiers = Devices.TabletLandscape)
    fun aMeasuredPedalGapIsSaidInSecondsOnATablet() =
        measuredPedals(LayoutSize(WidthClass.Expanded, HeightClass.Medium))

    @Test
    fun aFasterPassAnotherWayIsNotDoneWithGreenTimes() {
        show(Move.NotDone, 600_000, Problem.Gone, LayoutSize.Phone)
        assertTrue("the verdict has the time's colour", colorOf("Not done") !in listOf(gain, loss))
        assertEquals(gain, colorOf("Corner 0.60 s faster than before the cue"))
        assertEquals(gain, colorOf("Corner 0.30 s faster than the target"))
        compose.onNodeWithText("Problem gone, solved your own way").assertExists()
    }
}
