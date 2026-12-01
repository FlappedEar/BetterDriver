@file:Suppress("TooManyFunctions") // One screen, split into its sections.

package com.flappedear.betterdriver.feature.analysis

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flappedear.betterdriver.analysis.compare.ChartPoint
import com.flappedear.betterdriver.core.ui.BetterDriverTheme
import com.flappedear.betterdriver.core.ui.TrackTheme
import com.flappedear.betterdriver.core.ui.component.HealthCard
import com.flappedear.betterdriver.core.ui.component.HealthCardShape
import com.flappedear.betterdriver.core.ui.component.HealthDetail
import com.flappedear.betterdriver.core.ui.component.HealthIcon
import com.flappedear.betterdriver.core.ui.component.HealthValue
import com.flappedear.betterdriver.core.ui.component.HealthValueRow
import com.flappedear.betterdriver.core.ui.component.MiniBars
import com.flappedear.betterdriver.core.ui.component.MiniLine
import com.flappedear.betterdriver.core.ui.component.NumberText
import com.flappedear.betterdriver.core.ui.component.SectionTitle
import com.flappedear.betterdriver.core.ui.component.TrackLabel
import com.flappedear.betterdriver.format.formatDelta
import com.flappedear.betterdriver.format.formatLapTime
import com.flappedear.betterdriver.format.isDeltaGain
import com.flappedear.betterdriver.core.ui.layout.LayoutSize
import kotlin.math.roundToInt

/**
 * One session's analysis (FBBD-102 and FBBD-19, UI review round 14, UI-61 to UI-63 and UI-67): the fastest
 * lap and the theoretical best, where time goes (what the fastest lap leaves in each corner and
 * the other laps' largest losses), the lap compared with the fastest by distance (time delta and
 * speed, corners shaded, a cursor to read values), every lap's time, and the theoretical best
 * corner by corner with the compared lap's loss and the spread of the counted laps, one section
 * per tab (UI-62 B), and the compared lap on the map with its G-G diagram (FBBD-149). Tapping a lap
 * or a loss compares it. [onCoachPick] picks or unpicks a corner (segment id) for the spoken coach's
 * next session at the track (FBBD-148). [topBar] is the app's bar with its back button. [layout] is the
 * size class of the space the screen has (FBBD-40): it sets the map and the G-G diagram side by side or not.
 * [optimalVideo], when given, goes under the theoretical best: the optimal lap's video (FBBD-163).
 * [onProgression], when given, opens the progression over every session at the track (FBBD-181)
 * from the card that sets this session against the earlier ones.
 * [video], when given, is the Video tab after Car (FBBD-392): only a session with video has it, as on iOS.
 * [onExercisePick] keeps the exercise picked for the next session, or a skip (null) (FBBD-418);
 * [onExerciseAnswer] the answer to the result's optional question, or none (null) (FBBD-419).
 */
@Composable
fun AnalysisScreen(
    state: AnalysisState,
    onCompare: (lapIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
    onAction: () -> Unit = {},
    onCoachPick: (cornerId: String) -> Unit = {},
    layout: LayoutSize = LayoutSize.Phone,
    topBar: @Composable () -> Unit = {},
    optimalVideo: (@Composable () -> Unit)? = null,
    onProgression: (() -> Unit)? = null,
    video: (@Composable () -> Unit)? = null,
    onExercisePick: (ExercisePickUi, String?) -> Unit = { _, _ -> },
    onExerciseAnswer: (ExerciseResultUi, String?) -> Unit = { _, _ -> },
) {
    val exercise = ExerciseActions(onExercisePick, onExerciseAnswer)
    Column(modifier.fillMaxSize()) {
        topBar()
        when (state) {
            AnalysisState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            is AnalysisState.Unavailable -> NoLaps(state, onAction, video)
            is AnalysisState.Ready ->
                Ready(state.ui, onCompare, onCoachPick, optimalVideo, layout, onProgression, video, exercise)
        }
    }
}

/** The sections of the analysis, one per tab (UI-62 B). */
// parity-list:session-tabs
internal enum class AnalysisTab(val title: String, val icon: ImageVector) {
    Summary("Summary", AnalysisIcons.Summary),
    Compare("Compare", AnalysisIcons.Compare),
    Map("Map", AnalysisIcons.Map),
    Laps("Laps", AnalysisIcons.Laps),
    Corners("Corners", AnalysisIcons.Corners),

    /** The car's values and the heart rate (FBBD-176, UI-157 B). */
    Car("Car", AnalysisIcons.Car),

    /** The session's video with data, Watch and Save video (FBBD-392); only for a session with video, as on iOS. */
    Video("Video", AnalysisIcons.Video),
}

/** The tabs a session shows: Video only when it has video (FBBD-392). */
internal fun analysisTabs(video: Boolean): List<AnalysisTab> =
    AnalysisTab.entries.filter { it != AnalysisTab.Video || video }

/** The tab [saved] shows, Summary when it is a tab the session no longer has. */
internal fun shownTab(saved: Int, video: Boolean): AnalysisTab =
    analysisTabs(video).firstOrNull { it.ordinal == saved } ?: AnalysisTab.Summary

@Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList") // One branch per tab.
@Composable
private fun Ready(
    ui: AnalysisUi,
    onCompare: (Int) -> Unit,
    onCoachPick: (String) -> Unit,
    optimalVideo: (@Composable () -> Unit)?,
    layout: LayoutSize,
    onProgression: (() -> Unit)?,
    video: (@Composable () -> Unit)?,
    exercise: ExerciseActions,
) {
    var tab by rememberSaveable { mutableIntStateOf(AnalysisTab.Summary.ordinal) }
    // The Map tab's view, here so the next-session card can open Where to find time (UI-190 B).
    var mapView by rememberSaveable { mutableStateOf(MapView.Laps) }
    val whereToFindTime = {
        mapView = MapView.Line
        tab = AnalysisTab.Map.ordinal
    }
    // Picking a lap or a loss compares it, so the Compare tab opens.
    val compare: (Int) -> Unit = {
        onCompare(it)
        tab = AnalysisTab.Compare.ordinal
    }
    val shown = shownTab(tab, video != null)
    AnalysisTabRow(shown, video != null) { tab = it }
    TabPage(shown.ordinal) {
        val width = Modifier.widthIn(max = 720.dp).fillMaxWidth()
        // The map and the G-G diagram sit side by side on a wide screen, so their tab is wider.
        val wide = Modifier.widthIn(max = 1200.dp).fillMaxWidth()
        when (shown) {
            AnalysisTab.Summary -> {
                // As Apple Health (UI-307 A): Pinned, then Highlights, then the rest.
                SectionTitle(PinnedTitle, width)
                // The learning coach's result and pick, pinned first (UI-325 A, UI-323 B); never on Drive.
                ui.exercise?.let { ExerciseCards(it, exercise.pick, exercise.answer, width) }
                // What to work on next comes first (FBBD-20): the answer the session is analysed for.
                Focus(ui, compare, layout, width, whereToFindTime)
                BestLapCard(ui, width)
                // Heart rate under the best lap, only when the session recorded it (UI-107 A, UI-109).
                ui.heartRate?.let { HeartRateCard(it, ui.laps, width) }
                ui.progress?.let {
                    SectionTitle(HighlightsTitle, width)
                    Progress(it, width, onProgression)
                }
                LapTimes(ui, width, optimalVideo)
                // The conditions the lap times were driven in (FBBD-403), under them, with the last time here.
                ui.weather?.let { WeatherCard(it, width) }
                // Then what came of the last focus (FBBD-180): the loop closed. Under the lap times,
                // so the next focus and the best lap both stay on the first screen of a phone on its side.
                CoachingHistory(ui.coaching, ui.lastFocusWonBackSeconds, width)
                if (ui.gains.isNotEmpty() || ui.losses.isNotEmpty()) TimeGoes(ui, compare, onCoachPick, width)
                ui.gForces?.let { GForcesCard(it, width) }
                ui.acceleration?.let { AccelerationCard(it, width) }
                ui.quality?.let { QualityCard(it, width) }
            }
            AnalysisTab.Compare -> ui.compare?.let { Compare(it, width) }
                ?: Card(width) { Dim("No other counted lap to compare with the best lap.") }
            AnalysisTab.Map -> ui.map?.let { MapTab(it, layout, wide, ui.line, mapView) { v -> mapView = v } }
                ?: Card(width) { Dim("No map: the laps of this session have no usable GPS line.") }
            AnalysisTab.Laps -> Laps(ui, compare, width)
            AnalysisTab.Corners -> {
                Sectors(ui, width)
                CornerDetails(ui, width)
            }
            AnalysisTab.Car -> CarCards(ui.car, width)
            AnalysisTab.Video -> VideoTab(video, width)
        }
    }
}

/** What the learning coach's cards do when tapped (FBBD-418, FBBD-419). */
internal class ExerciseActions(
    val pick: (ExercisePickUi, String?) -> Unit,
    val answer: (ExerciseResultUi, String?) -> Unit,
)

/** The Video tab's content, in the width of the other tabs' cards. */
@Composable
internal fun VideoTab(video: (@Composable () -> Unit)?, modifier: Modifier) {
    Box(modifier.testTag("video-tab")) { video?.invoke() }
}

/**
 * The analysis's tab row: six tabs, seven with Video, fit a phone's width as icons with small names,
 * like the bottom bar (UI-163 C). [onTab] gets the tab's ordinal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AnalysisTabRow(tab: AnalysisTab, video: Boolean, onTab: (Int) -> Unit) {
    val tabs = analysisTabs(video)
    PrimaryTabRow(
        selectedTabIndex = tabs.indexOf(tab).coerceAtLeast(0),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        tabs.forEach { t ->
            Tab(selected = tab == t, onClick = { onTab(t.ordinal) }) {
                Column(
                    Modifier.padding(vertical = TabPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(t.icon, contentDescription = null, Modifier.size(TabIconSize))
                    Text(t.title, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** One tab's cards in a scrolling column. Each tab opens at its top: a new scroll state whenever the tab changes. */
@Composable
internal fun TabPage(tab: Int, content: @Composable ColumnScope.() -> Unit) {
    key(tab) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

/** The summary's section titles (UI-307 A). */
const val PinnedTitle = "Pinned"
const val HighlightsTitle = "Highlights"

/**
 * The best actual lap, pinned (UI-307 A): its time large in purple, the realistic optimal under it,
 * and every counted lap as a tiny bar, the best tallest. The other two lap times are in [LapTimes].
 */
@Composable
private fun BestLapCard(ui: AnalysisUi, modifier: Modifier) {
    val c = TrackTheme.colors
    val counted = ui.laps.filter { it.deltaSeconds != null }.map { it.millis / MillisPerSecond }
    HealthCard(modifier, title = BestActualLapLabel, icon = HealthIcon.Laps, trailing = "Lap ${ui.bestLapNumber}") {
        HealthValueRow(chart = { MiniBars(counted, MaterialTheme.colorScheme.primary, c.best) }) {
            HealthValue(formatLapTime(ui.bestLapMillis), color = c.best)
            if (ui.realisticMillis != null) {
                HealthDetail("${RealisticOptimalLabel.lowercase()} ${realisticText(ui, ::formatLapTime)}")
            }
        }
    }
}

/**
 * The three lap times side by side, never one name for two of them (FBBD-178): the best actual lap
 * and the realistic optimal, the raw theoretical best under them, smaller, with how sure the time to
 * gain is and the optimal lap's video.
 */
@Composable
private fun LapTimes(ui: AnalysisUi, modifier: Modifier, optimalVideo: (@Composable () -> Unit)? = null) {
    val c = TrackTheme.colors
    Card(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Figure(
                BestActualLapLabel,
                formatLapTime(ui.bestLapMillis),
                "Lap ${ui.bestLapNumber}",
                c.best,
                Modifier.weight(1f),
            )
            Figure(
                RealisticOptimalLabel,
                realisticText(ui, ::formatLapTime),
                realisticDetail(ui),
                if (ui.realisticGainSeconds != null && !ui.gainConfidence.doubtful) c.gain else c.text,
                Modifier.weight(1f),
            )
        }
        Figure(
            RawTheoreticalBestLabel,
            theoreticalText(ui, ::formatLapTime),
            if (ui.gainSeconds == null) {
                "Best of each corner, never driven as one lap"
            } else {
                "${gainText(ui, ::formatDelta)} s · best of each corner, never driven as one lap"
            },
            c.textDim,
            Modifier.fillMaxWidth(),
            size = RawTheoreticalSize,
        )
        if (ui.gainSeconds != null) ConfidenceNote(ui.gainConfidence, about = "Time to gain")
        if (ui.theoreticalMillis != null) ProvenanceLegend()
        optimalVideo?.invoke()
    }
}

private const val MillisPerSecond = 1000.0

@Composable
internal fun Figure(
    label: String,
    value: String,
    detail: String,
    color: Color,
    modifier: Modifier,
    size: Dp = FigureSize,
) {
    Column(modifier) {
        TrackLabel(label)
        NumberText(value, size = size, color = color, weight = FontWeight.SemiBold)
        Dim(detail)
    }
}

private val FigureSize = 26.dp

/** The raw theoretical best is a reference, not a target: smaller than the two lap times above it. */
private val RawTheoreticalSize = 20.dp

@Composable
private fun Compare(ui: CompareUi, modifier: Modifier) {
    val c = TrackTheme.colors
    var cursor by rememberSaveable(ui.otherNumber) { mutableStateOf<Double?>(null) }
    val corner = MaterialTheme.colorScheme.surfaceVariant
    val grid = MaterialTheme.colorScheme.outline
    Card(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Lap ${ui.otherNumber}", color = c.cold, fontWeight = FontWeight.SemiBold)
            Dim(" vs best lap ")
            Text("${ui.referenceNumber}", color = c.best, fontWeight = FontWeight.SemiBold)
        }
        CursorReadout(ui, cursor)
        TrackLabel(marked("Time delta", DeltaProvenance))
        LapChart(
            lines = listOf(ChartLine(ui.delta, c.warning)),
            lengthMeters = ui.lengthMeters,
            corners = ui.corners,
            cornerColor = corner,
            gridColor = grid,
            cursorColor = c.text,
            cursorMeters = cursor,
            onCursor = { cursor = it },
            modifier = Modifier.fillMaxWidth().height(110.dp),
            zeroLine = true,
        )
        TrackLabel(marked("Speed, km/h", ui.speedProvenance))
        LapChart(
            lines = listOf(ChartLine(ui.referenceSpeed, c.best), ChartLine(ui.otherSpeed, c.cold)),
            lengthMeters = ui.lengthMeters,
            corners = ui.corners,
            cornerColor = corner,
            gridColor = grid,
            cursorColor = c.text,
            cursorMeters = cursor,
            onCursor = { cursor = it },
            modifier = Modifier.fillMaxWidth().height(150.dp),
        )
        Row {
            Dim("0 m", Modifier.weight(1f))
            Dim("${ui.lengthMeters.roundToInt()} m")
        }
        // Where each lap brakes, coasts, corners and drives (FBBD-175), on the same distance scale.
        if (ui.hasStates) DrivingStatesStrip(ui)
        ProvenanceLegend()
    }
}

@Composable
private fun CursorReadout(ui: CompareUi, cursor: Double?) {
    val c = TrackTheme.colors
    if (cursor == null) {
        Dim("Touch the charts to read a point. Shaded: corners.")
        return
    }
    fun speed(runs: List<List<ChartPoint>>) =
        marked(valueAt(runs, cursor)?.let { "${it.roundToInt()}" } ?: Missing, ui.speedProvenance)
    val delta = valueAt(ui.delta, cursor)
    val corner = ui.corners.firstOrNull { inBand(it, cursor) }?.name
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Dim("${cursor.roundToInt()} m" + (corner?.let { " · $it" } ?: ""))
        Text(
            marked(delta?.let(::formatDelta) ?: Missing, DeltaProvenance),
            color = when {
                delta == null -> c.textDim
                isDeltaGain(delta) -> c.gain
                else -> c.loss
            },
            fontWeight = FontWeight.SemiBold,
        )
        Text(speed(ui.referenceSpeed), color = c.best)
        Text(speed(ui.otherSpeed), color = c.cold)
    }
}

private fun inBand(band: CornerBand, meters: Double) = if (band.endMeters >= band.startMeters) {
    meters in band.startMeters..band.endMeters
} else {
    meters >= band.startMeters || meters <= band.endMeters
}

/**
 * The session's heart rate (FBBD-225, UI-107 A), pinned as a card (UI-307 A): the average large,
 * lowest to highest and the strap under it, and each lap's average as a tiny line.
 */
@Composable
private fun HeartRateCard(hr: HeartRateUi, laps: List<LapRow>, modifier: Modifier) {
    val byLap = laps.mapNotNull { it.heartRate?.averageBpm?.toDouble() }
    HealthCard(modifier, title = HeartRateTitle, icon = HealthIcon.Heart, trailing = "${hr.minutes} min") {
        HealthValueRow(chart = { MiniLine(byLap, MaterialTheme.colorScheme.primary) }) {
            HealthValue("${hr.averageBpm}", unit = "bpm avg")
            HealthDetail(listOfNotNull("${hr.minBpm} – ${hr.maxBpm}", hr.device).joinToString(" · "))
        }
    }
}

/** The heart rate card's heading. */
const val HeartRateTitle = "Heart rate"

/** Wide enough for "188 · 199". */
private val LapHeartRateWidth = 76.dp

@Composable
private fun Laps(ui: AnalysisUi, onCompare: (Int) -> Unit, modifier: Modifier) {
    val c = TrackTheme.colors
    // A heart rate column only when the session recorded heart rate (UI-107 A, UI-109).
    val heartRate = ui.laps.any { it.heartRate != null }
    Card(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackLabel("Laps · tap one to compare", Modifier.weight(1f))
            if (heartRate) TrackLabel("bpm avg · max")
        }
        for (lap in ui.laps) {
            val compared = ui.compare?.otherNumber == lap.number
            val counted = lap.deltaSeconds != null
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (compared) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                    .clickable(enabled = counted && !lap.best) { onCompare(lap.index) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(8.dp).background(
                        when {
                            lap.best -> c.best
                            compared -> c.cold
                            else -> Color.Transparent
                        },
                        CircleShape,
                    ),
                )
                Spacer(Modifier.width(8.dp))
                Dim("Lap ${lap.number}", Modifier.width(56.dp))
                Text(
                    formatLapTime(lap.millis),
                    color = if (lap.best) c.best else if (counted) c.text else c.textDim,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                when {
                    lap.note.isNotEmpty() -> Dim(lap.note, color = c.warning)
                    lap.best -> Dim("Best", color = c.best)
                    lap.deltaSeconds != null -> Text(formatDelta(checkNotNull(lap.deltaSeconds)), color = c.loss)
                }
                if (heartRate) LapHeartRateCell(lap.heartRate)
            }
        }
    }
}

/** A lap's average and highest heart rate; empty for a lap without heart rate (UI-109). */
@Composable
private fun LapHeartRateCell(heartRate: LapHeartRate?) {
    Text(
        heartRate?.let { "${it.averageBpm} · ${it.maxBpm}" }.orEmpty(),
        color = TrackTheme.colors.textDim,
        textAlign = TextAlign.End,
        modifier = Modifier.width(LapHeartRateWidth),
    )
}

@Composable
private fun Sectors(ui: AnalysisUi, modifier: Modifier) {
    val c = TrackTheme.colors
    Card(modifier) {
        TrackLabel("Raw theoretical best by corner")
        ui.sectorsNote?.let { Dim(it) }
        if (ui.sectors.isEmpty()) return@Card
        // With a single counted lap there is no compared lap, and no column for it, as in the corner details.
        val compared = comparedColumn(ui)
        Row {
            Dim("", Modifier.weight(1f))
            Dim("Best", Modifier.width(76.dp))
            compared?.let { Dim(it, Modifier.width(64.dp)) }
            Dim("Spread", Modifier.width(SpreadWidth))
        }
        for (s in ui.sectors) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.name,
                    color = if (s.corner) c.text else c.textDim,
                    modifier = Modifier.weight(1f),
                )
                Column(Modifier.width(76.dp)) {
                    Text(s.bestSeconds?.let(::seconds) ?: Missing, fontWeight = FontWeight.SemiBold)
                    s.bestLapNumber?.let { Dim("lap $it") }
                }
                if (compared != null) {
                    Text(
                        s.lossSeconds?.let(::formatDelta) ?: Missing,
                        color = if ((s.lossSeconds ?: 0.0) > MeaningfulLossSeconds) c.loss else c.textDim,
                        modifier = Modifier.width(64.dp),
                    )
                }
                Dim(s.spreadSeconds?.let(::seconds) ?: Missing, Modifier.width(SpreadWidth))
            }
        }
    }
}

private val SpreadWidth = 52.dp

/**
 * The raw theoretical best by corner's column of the compared lap: "Lap 5"; null with a single
 * counted lap, which has nothing to be compared with (never a bare "Lap ").
 */
internal fun comparedColumn(ui: AnalysisUi): String? = ui.compare?.otherNumber?.let { "Lap $it" }

@Composable
internal fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, HealthCardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** The legend line: what [NotMeasuredMark] means (FBBD-174). */
@Composable
internal fun ProvenanceLegend(modifier: Modifier = Modifier) {
    Dim(ProvenanceLegendText, modifier.testTag(ProvenanceLegendTag))
}

@Composable
internal fun Dim(text: String, modifier: Modifier = Modifier, color: Color = TrackTheme.colors.textDim) {
    Text(text, modifier = modifier, color = color, style = MaterialTheme.typography.bodyMedium)
}

/**
 * A conclusion's confidence next to it (FBBD-177): "High confidence", or below High its level and
 * why, in the warning colour.
 */
@Composable
internal fun ConfidenceNote(confidence: ConfidenceUi, modifier: Modifier = Modifier, about: String? = null) {
    val c = TrackTheme.colors
    val text = if (about == null) confidence.note else "$about: ${confidence.note}"
    Dim(text, modifier, color = if (confidence.doubtful) c.warning else c.textDim)
}

@Preview(widthDp = 400, heightDp = 1400)
@Composable
private fun AnalysisScreenPreview() {
    BetterDriverTheme {
        Box(Modifier.background(MaterialTheme.colorScheme.background)) {
            AnalysisScreen(AnalysisState.Ready(PreviewUi.copy(map = PreviewMap)), onCompare = {})
        }
    }
}

private val TabPadding = 8.dp
private val TabIconSize = 20.dp
