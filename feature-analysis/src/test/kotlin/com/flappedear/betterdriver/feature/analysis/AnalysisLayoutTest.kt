package com.flappedear.betterdriver.feature.analysis

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.flappedear.betterdriver.analysis.line.perfectLapScene
import com.flappedear.betterdriver.core.ui.testing.AppScreen
import com.flappedear.betterdriver.core.ui.testing.Devices
import com.flappedear.betterdriver.core.ui.testing.RegisterComponentActivity
import com.flappedear.betterdriver.core.ui.testing.edgeToEdge
import com.flappedear.betterdriver.core.ui.testing.deviceLayout
import com.flappedear.betterdriver.core.ui.testing.layoutProblems
import com.flappedear.betterdriver.core.ui.testing.saveScreenshot
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A session's analysis on a phone and a tablet, upright and sideways (FBBD-40), every tab with
 * the example analysis: no text clipped, overlapping or out of the window, nothing scrolling
 * sideways. The open tab survives a rotation. Pictures go to build/outputs/roborazzi/layout/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class AnalysisLayoutTest(private val device: String) {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComponentActivity()).around(compose)

    @Test
    fun everyTabLaysOutCleanly() {
        compose.edgeToEdge()
        // With video: all seven tabs (FBBD-392).
        compose.setContent { AppScreen { Analysis(video = true) } }
        val problems = ArrayList<String>()
        AnalysisTab.entries.forEach { t ->
            tab(t).performClick()
            compose.waitForIdle()
            // Roborazzi keeps names ending in "_compare" for itself.
            compose.saveScreenshot(device, "analysis_${t.name.lowercase()}_tab")
            problems += compose.layoutProblems().map { "${t.title}: $it" }
        }
        check(problems.isEmpty()) { "session analysis on $device (FBBD-40):\n" + problems.joinToString("\n") }
    }

    /**
     * What to work on next (FBBD-20) is the first thing on the summary, above the best lap: the
     * primary focus, and its secondary ones.
     */
    @Test
    fun nextSessionComesFirst() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        compose.waitForIdle()
        // Measured unclipped: on a phone on its side the pinned best lap is below the fold.
        val next = compose.onNodeWithTag(NextSessionTag).fetchSemanticsNode()
        val best = compose.onAllNodes(hasText(BestActualLapLabel))[0].fetchSemanticsNode()
        val nextBottom = next.positionInRoot.y + next.size.height
        check(nextBottom <= best.positionInRoot.y) {
            "next session ends at $nextBottom, best lap at ${best.positionInRoot.y} on $device"
        }
        compose.onNodeWithTag(PrimaryFocusTag).assertIsDisplayed().assert(hasText("Corners 2–3"))
    }

    /**
     * The learning coach's result and pick are pinned first on the Summary (UI-325 A, UI-323 B), above
     * the next-session focus: the result, its question's answers in the card (UI-326 A), then one line
     * per exercise (UI-324 B). A tap picks, skips or answers.
     */
    @Test
    fun exerciseResultAndPickPinnedFirst() {
        val picked = ArrayList<String?>()
        val answered = ArrayList<String?>()
        compose.edgeToEdge()
        compose.setContent {
            AppScreen {
                AnalysisScreen(
                    AnalysisState.Ready(PreviewUi.copy(map = PreviewMap, exercise = PreviewExercise)),
                    onCompare = {},
                    layout = deviceLayout(),
                    onExercisePick = { _, id -> picked += id },
                    onExerciseAnswer = { _, a -> answered += a },
                )
            }
        }
        compose.waitForIdle()
        compose.saveScreenshot(device, "analysis_exercise_cards")
        val problems = compose.layoutProblems()
        check(problems.isEmpty()) { "exercise cards on $device:\n" + problems.joinToString("\n") }
        fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y
        check(top(ExerciseResultTag) < top(ExercisePickTag) && top(ExercisePickTag) < top(NextSessionTag)) {
            "result at ${top(ExerciseResultTag)}, pick at ${top(ExercisePickTag)}, " +
                "next at ${top(NextSessionTag)} on $device"
        }
        compose.onNode(hasText("Why the gap?")).assertExists()
        compose.onNodeWithTag(ExerciseAnswerTagPrefix + "onPurpose").performScrollTo().performClick()
        compose.onNode(hasText("Corner 9 · Brake to throttle")).assertExists()
        compose.onNode(hasText("1.3 s → 0.4 s or less off both pedals")).assertExists()
        compose.onNodeWithTag(ExerciseOptionTagPrefix + "s2/brakeToThrottle/c9").performScrollTo().performClick()
        compose.onNodeWithTag(ExerciseSkipTag).performScrollTo().performClick()
        check(answered == listOf("onPurpose")) { "answered $answered" }
        check(picked == listOf("s2/brakeToThrottle/c9", null)) { "picked $picked" }
    }

    /**
     * What came of the last focus (FBBD-180) follows the lap times, so the next focus and the best
     * lap stay first. Measured unclipped: on a phone on its side the history is below the fold.
     */
    @Test
    fun coachingHistoryAfterTheLapTimes() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        compose.waitForIdle()
        fun top(node: SemanticsNode) = node.positionInRoot.y
        val next = compose.onNodeWithTag(NextSessionTag).fetchSemanticsNode()
        val best = compose.onAllNodes(hasText(BestActualLapLabel))[0].fetchSemanticsNode()
        val history = compose.onNodeWithTag(CoachingHistoryTag).fetchSemanticsNode()
        val nextBottom = top(next) + next.size.height
        check(nextBottom <= top(best) && top(best) < top(history)) {
            "next session at ${top(next)}..$nextBottom, best lap at ${top(best)}, history at ${top(history)} on $device"
        }
        compose.onNode(hasText("Learned") and hasAnyAncestor(hasTestTag(CoachingHistoryTag))).assertExists()
    }

    /**
     * The way to the progression at the track (FBBD-181) sits in the card against earlier sessions,
     * under the best lap, so the summary still opens on the next focus and the best lap.
     */
    @Test
    fun progressionLinkUnderTheBestLap() {
        var opened = false
        compose.edgeToEdge()
        compose.setContent {
            AppScreen {
                AnalysisScreen(
                    AnalysisState.Ready(PreviewUi.copy(map = PreviewMap)),
                    onCompare = {},
                    layout = deviceLayout(),
                    onProgression = { opened = true },
                )
            }
        }
        compose.waitForIdle()
        val next = compose.onNodeWithTag(NextSessionTag).fetchSemanticsNode()
        val best = compose.onAllNodes(hasText(BestActualLapLabel))[0].fetchSemanticsNode()
        val link = compose.onNodeWithTag(ProgressionLinkTag).fetchSemanticsNode()
        val nextBottom = next.positionInRoot.y + next.size.height
        check(nextBottom <= best.positionInRoot.y && best.positionInRoot.y < link.positionInRoot.y) {
            "next at ${next.positionInRoot.y}, best lap at ${best.positionInRoot.y}, link at ${link.positionInRoot.y}"
        }
        compose.onNodeWithTag(ProgressionLinkTag).performScrollTo().performClick()
        check(opened) { "the progression did not open" }
    }

    /**
     * Consistency on the summary is the typical (median) lap and the spread of the middle half
     * (FBBD-175), in the card against earlier sessions, under the next focus and the best lap.
     */
    @Test
    fun typicalLapAndSpreadUnderTheBestLap() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        compose.waitForIdle()
        val best = compose.onAllNodes(hasText(BestActualLapLabel))[0].fetchSemanticsNode()
        val typical = compose.onNodeWithTag(TypicalLapTag).assert(hasText("Typical lap 1:21.74")).fetchSemanticsNode()
        check(best.positionInRoot.y < typical.positionInRoot.y) { "typical lap above the best lap on $device" }
        compose.onAllNodes(hasText("Lap spread 0.42 s")).assertCountEquals(1)
    }

    /**
     * The Car tab (FBBD-176, UI-157 B) shows the pedals by lap, all four temperatures by lap (a lap
     * without one shows a dash) and the heart rate chart; a lap without pedals says so instead of a bar.
     */
    @Test
    fun carTabShowsPedalsTemperaturesAndHeartRate() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        tab(AnalysisTab.Car).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(PedalCardTag).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Not recorded")).assertExists()
        compose.onNodeWithTag(TemperatureCardTag).performScrollTo().assertIsDisplayed()
        // The third lap's gearbox was not recorded: a dash, never a zero.
        compose.onAllNodes(hasText("—")).assertCountEquals(1)
        compose.onNodeWithTag(HeartRateChartTag).performScrollTo().assertIsDisplayed()
    }

    /**
     * On the FR-S (FBBD-322): the steering card with the most lock each way, the time over 90° and
     * the best lap's wheel (UI-250 A), and the brake pressure figures in bar on the pedal card (UI-251 A).
     */
    @Test
    fun carTabShowsSteeringAndBrakePressure() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        tab(AnalysisTab.Car).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SteeringCardTag).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Most left 183°")).assertExists()
        compose.onNode(hasText("Over 90° 11 s/lap")).assertExists()
        compose.onNode(hasText("Best lap, 1:21.24. Up = left, down = right.")).assertExists()
        compose.onNodeWithTag(BrakePressureTag, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Hardest brake 51 bar")).assertExists()
        compose.onNode(hasText("Brake 50 % + 9.0 s/lap")).assertExists()
    }

    /**
     * The Compare tab shows what each lap's car was doing along the lap and how long each coasted
     * (FBBD-175), marked as inferred; the Corners tab shows each corner's coasting, marked too.
     */
    @Test
    fun drivingStatesOnCompareAndCoastingOnCorners() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        tab(AnalysisTab.Compare).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(DrivingStatesTag).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Coasting: lap 2 ≈1.32 s · lap 3 ≈2.05 s")).performScrollTo().assertIsDisplayed()
        tab(AnalysisTab.Corners).performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText(CoastingLabel))[0].performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText("≈0.12 s"))[0].assertExists()
    }

    /** The coach line shows only where the spoken coach will work on the focus first. */
    @Test
    fun coachLineOnlyWhereTheCoachWorksOnTheFocus() {
        compose.setContent { AppScreen { Analysis() } }
        compose.waitForIdle()
        compose.onAllNodes(hasText(CoachFocusFirstText)).assertCountEquals(0)
    }

    @Test
    fun coachLineWhereTheCoachWorksOnTheFocus() {
        compose.setContent { AppScreen { Analysis(coachFocusFirst = true) } }
        compose.waitForIdle()
        compose.onAllNodes(hasText(CoachFocusFirstText)).assertCountEquals(1)
    }

    /**
     * Heart rate (FBBD-225, UI-107 A): a card under the best lap, and each lap's average and highest
     * in the laps. A lap without heart rate has an empty cell, never 0 (UI-109).
     */
    @Test
    fun heartRateUnderTheBestLapAndInTheLaps() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        compose.waitForIdle()
        val best = compose.onAllNodes(hasText(BestActualLapLabel))[0].fetchSemanticsNode()
        val hr = compose.onNode(hasText(HeartRateTitle)).fetchSemanticsNode()
        compose.onNode(hasText("96 – 161 · Polar H10 1234")).assertExists()
        check(best.positionInRoot.y < hr.positionInRoot.y) {
            "best lap at ${best.positionInRoot.y}, heart rate at ${hr.positionInRoot.y} on $device"
        }
        tab(AnalysisTab.Laps).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("BPM AVG · MAX")).assertExists()
        compose.onNode(hasText("138 · 158")).assertExists()
        compose.onAllNodes(hasText("0 · 0")).assertCountEquals(0)
    }

    /** A session without heart rate shows none: no card, no column (UI-109). */
    @Test
    fun noHeartRateWithoutIt() {
        val laps = PreviewUi.laps.map { it.copy(heartRate = null) }
        val ui = PreviewUi.copy(map = PreviewMap, heartRate = null, laps = laps)
        compose.setContent {
            AppScreen { AnalysisScreen(AnalysisState.Ready(ui), onCompare = {}, layout = deviceLayout()) }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText(HeartRateTitle, substring = true)).assertCountEquals(0)
        tab(AnalysisTab.Laps).performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText("BPM", substring = true)).assertCountEquals(0)
    }

    /** Rotating the device recreates the activity: the open tab stays open. */
    @Test
    fun openTabSurvivesRotation() {
        compose.edgeToEdge()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { AppScreen { Analysis() } }
        tab(AnalysisTab.Laps).performClick()
        tab(AnalysisTab.Laps).assertIsSelected()
        restoration.emulateSavedInstanceStateRestore()
        tab(AnalysisTab.Laps).assertIsSelected()
    }

    /**
     * Turned with Where to find time open on a corner and the perfect lap in 3D paused (FBBD-323):
     * after the activity is made again, the Map tab, the view, the corner and the paused player
     * are all as they were.
     */
    @Test
    fun whereToFindTimeAndPerfectLapSurviveRotation() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { AppScreen { Analysis(perfectLap = true) } }
        tab(AnalysisTab.Map).performClick()
        compose.onNodeWithTag(MapViewTagPrefix + MapView.Line.name).performClick()
        compose.onNodeWithTag(LineRowTagPrefix + "T4").performScrollTo().performClick()
        compose.onNode(hasText("‹ All corners")).assertExists()
        // The player animates every frame while it plays, so the clock moves by hand until it is paused.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag(PerfectLapButtonTag).performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNode(hasContentDescription("Pause")).performClick()
        compose.mainClock.advanceTimeBy(100)
        compose.mainClock.autoAdvance = true
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag(PerfectLapPlayerTag).assertExists()
        compose.onNode(hasContentDescription("Play")).assertExists()
        tab(AnalysisTab.Map).assertIsSelected()
        compose.onNode(hasText("‹ All corners")).assertExists()
    }

    /**
     * Where to find time (FBBD-306, UI-167 B) is the Map tab's second view: the whole lap with a
     * list ranked by time to find, and a corner opened from the list says what to do there.
     */
    @Test
    fun whereToFindTimeLaysOutCleanly() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        tab(AnalysisTab.Map).performClick()
        compose.onNodeWithTag(MapViewTagPrefix + MapView.Line.name).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(LineViewTag).assertExists()
        compose.saveScreenshot(device, "analysis_line_view")
        val problems = compose.layoutProblems().map { "list: $it" }.toMutableList()
        // Most time to find first.
        val rows = compose.onAllNodes(hasTestTagPrefix(LineRowTagPrefix)).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.TestTag].removePrefix(LineRowTagPrefix) }
        check(rows.take(2) == listOf("T4", "T1")) { "rows $rows" }
        compose.onNodeWithTag(LineRowTagPrefix + "T4").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Apex 8 m later")).assertExists()
        compose.onNode(hasText("‹ All corners")).assertExists()
        // Why the exit was slow (FBBD-518): the typical lap's chain, its steps and both speeds.
        compose.onNodeWithTag(ChainCardTag).performScrollTo().assertExists()
        compose.onNodeWithTag(ChainChartTag).assertExists()
        compose.onNode(hasText("3.6 km/h slower · 17 m later")).assertExists()
        compose.saveScreenshot(device, "analysis_line_corner")
        problems += compose.layoutProblems().map { "corner: $it" }
        check(problems.isEmpty()) { "where to find time on $device:\n" + problems.joinToString("\n") }
    }

    /** The perfect lap in 3D (FBBD-308) opens full screen from the header of Where to find time (UI-184 A). */
    @Test
    fun perfectLapOpensFromWhereToFindTime() {
        compose.setContent { AppScreen { Analysis(perfectLap = true) } }
        tab(AnalysisTab.Map).performClick()
        compose.onNodeWithTag(MapViewTagPrefix + MapView.Line.name).performClick()
        compose.waitForIdle()
        check(compose.layoutProblems().isEmpty()) { "header on $device: ${compose.layoutProblems()}" }
        // The player animates every frame, so the clock moves by hand from here.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag(PerfectLapButtonTag).performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(PerfectLapPlayerTag).assertExists()
        compose.onNode(hasText("Save video")).assertExists()
    }

    /**
     * Round 45: the next-session card keeps its answer and links to Where to find time (UI-190 B),
     * one tap opening it in the Map tab; the last focus says the time won back on top (UI-191 A).
     */
    @Test
    fun nextSessionLinksToWhereToFindTimeAndLastFocusSaysTimeWonBack() {
        compose.edgeToEdge()
        compose.setContent { AppScreen { Analysis() } }
        compose.waitForIdle()
        compose.onNodeWithTag(WonBackTag).assertExists()
        compose.onNode(hasText("Faster, no cue") and hasAnyAncestor(hasTestTag(CoachingHistoryTag))).assertExists()
        compose.onNode(hasText(ProofNote)).assertExists()
        compose.onNodeWithTag(WhereToFindTimeTag).assertIsDisplayed()
        compose.onNode(hasText("Where to find time ≈ 0.42 s ›")).assertExists()
        compose.onNodeWithTag(WhereToFindTimeTag).performClick()
        compose.waitForIdle()
        tab(AnalysisTab.Map).assertIsSelected()
        compose.onNodeWithTag(LineViewTag).assertExists()
    }

    /**
     * Video is the last tab, after Car, only for a session with video (FBBD-392), as on iOS; the tab
     * shows what the app gives it.
     */
    @Test
    fun videoTabAfterCarOnlyWithVideo() {
        compose.edgeToEdge()
        var video by mutableStateOf(false)
        compose.setContent { AppScreen { Analysis(video = video) } }
        compose.waitForIdle()
        compose.onAllNodes(hasText(AnalysisTab.Video.title) and IsTab).assertCountEquals(0)
        video = true
        compose.waitForIdle()
        val tabs = compose.onAllNodes(IsTab).fetchSemanticsNodes().sortedBy { it.positionInRoot.x }
        check(tabs.size == AnalysisTab.entries.size) { "${tabs.size} tabs on $device" }
        val last = tabs.last().config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString()
        check(last == AnalysisTab.Video.title) { "last tab is $last on $device" }
        tab(AnalysisTab.Video).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(VideoSlot)).assertIsDisplayed()
    }

    private fun hasTestTagPrefix(prefix: String) = SemanticsMatcher("test tag starts with $prefix") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private fun tab(t: AnalysisTab) = compose.onNode(hasText(t.title) and IsTab)

    private companion object {
        // By role: the Map tab's view chips (Laps, Where to find time) are selectable too.
        val IsTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    }
}

private const val VideoSlot = "The session's video"

@Composable
private fun Analysis(coachFocusFirst: Boolean = false, perfectLap: Boolean = false, video: Boolean = false) {
    val line = if (perfectLap) PreviewLine.copy(scene = perfectLapScene(previewPerfectLapPlan())) else PreviewLine
    AnalysisScreen(
        AnalysisState.Ready(
            PreviewUi.copy(map = PreviewMap, coachFocusFirst = coachFocusFirst, line = LineState.Ready(line)),
        ),
        onCompare = {},
        layout = deviceLayout(),
        video = if (video) ({ Text(VideoSlot) }) else null,
    )
}

/** The learning coach's cards as Jastrząb's T9 gives them (FBBD-418, FBBD-419). */
private val PreviewExercise = ExerciseCardsUi(
    result = ExerciseResultUi(
        "sim", "s1", "notDone", "Exercise · Not done yet",
        "Corner 9: 1.3 s off both pedals (before: 1.4 s, aim 0.4 s).",
        question = "Why the gap?",
        answers = listOf(
            "traffic" to "Traffic", "carMoving" to "Car moving", "onPurpose" to "On purpose", "notSure" to "Not sure",
        ).map { (id, w) -> ExerciseAnswerUi(id, w) },
        notDone = true,
    ),
    pick = ExercisePickUi(
        "sim", "s2",
        listOf(
            ExerciseOptionUi(
                "s2/brakeToThrottle/c9", "Corner 9 · Brake to throttle", "1.3 s → 0.4 s or less off both pedals",
            ),
            ExerciseOptionUi("s2/focus/c3", "Corner 3 · Focus corner", "0.59 s a lap there"),
        ),
    ),
)

@Config(qualifiers = Devices.PhonePortrait)
class AnalysisLayoutPhonePortraitTest : AnalysisLayoutTest("phone-portrait")

@Config(qualifiers = Devices.PhoneLandscape)
class AnalysisLayoutPhoneLandscapeTest : AnalysisLayoutTest("phone-landscape")

@Config(qualifiers = Devices.TabletPortrait)
class AnalysisLayoutTabletPortraitTest : AnalysisLayoutTest("tablet-portrait")

@Config(qualifiers = Devices.TabletLandscape)
class AnalysisLayoutTabletLandscapeTest : AnalysisLayoutTest("tablet-landscape")
