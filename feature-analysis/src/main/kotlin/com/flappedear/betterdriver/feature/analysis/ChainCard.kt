package com.flappedear.betterdriver.feature.analysis

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flappedear.betterdriver.analysis.line.ChainRole
import com.flappedear.betterdriver.analysis.line.ChainSpeed
import com.flappedear.betterdriver.analysis.line.ChainSpeeds
import com.flappedear.betterdriver.core.ui.TrackTheme
import com.flappedear.betterdriver.core.ui.component.TrackLabel
import com.flappedear.betterdriver.format.fixed
import kotlin.math.abs

/** Test tags of the chain under a corner's to-do, and of its speed chart. */
const val ChainCardTag = "line-chain"
const val ChainChartTag = "line-chain-chart"

/**
 * Why the exit was slow (FBBD-518): the typical lap's chain through the corner (UI-333 A), as steps
 * top to bottom (UI-331 A), orange where the time starts to go and red what follows, both speeds
 * through the corner (UI-332 B), and the time per stretch.
 */
@Composable
internal fun ChainCard(chain: ChainUi, modifier: Modifier = Modifier) {
    Column(modifier.testTag(ChainCardTag), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            TrackLabel(ChainUi.Title, Modifier.weight(1f))
            Text(
                "${seconds(chain.gainSeconds)} s per lap",
                color = TrackTheme.colors.warning,
                fontWeight = FontWeight.Bold,
            )
        }
        Dim(ChainUi.Subtitle)
        Column {
            chain.steps.forEachIndexed { i, step -> StepRow(step, last = i == chain.steps.lastIndex) }
        }
        chain.note?.let { Dim(it) }
        Dim(ChainUi.Key)
        SpeedChart(chain.speeds)
        if (chain.stretches.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                chain.stretches.forEach { StretchBox(it, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun roleColor(role: ChainRole): Color {
    val c = TrackTheme.colors
    return when (role) {
        ChainRole.Origin -> c.warning
        ChainRole.Follows -> c.loss
        ChainRole.Same -> c.textDim
    }
}

@Composable
private fun StepRow(step: ChainStepUi, last: Boolean) {
    val c = TrackTheme.colors
    val color = roleColor(step.role)
    Row {
        Column(Modifier.width(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .padding(top = 4.dp)
                    .size(12.dp)
                    .background(if (step.role == ChainRole.Same) Color.Transparent else color, CircleShape)
                    .border(2.dp, color, CircleShape),
            )
            if (!last) Box(Modifier.width(2.dp).height(26.dp).background(c.line))
        }
        Column(Modifier.padding(start = 10.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    step.title,
                    color = if (step.role == ChainRole.Same) c.textDim else c.text,
                    fontWeight = if (step.role == ChainRole.Origin) FontWeight.Bold else FontWeight.Medium,
                )
                roleText(step.role)?.let {
                    Text(
                        "  · $it",
                        color = color,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Dim(step.value)
        }
    }
}

private fun roleText(role: ChainRole) = when (role) {
    ChainRole.Origin -> "STARTS HERE"
    ChainRole.Follows -> "FOLLOWS"
    ChainRole.Same -> null
}

@Composable
private fun StretchBox(stretch: ChainStretchUi, modifier: Modifier) {
    val c = TrackTheme.colors
    val gained = stretch.seconds < 0.0
    Column(
        modifier
            .background(c.line.copy(alpha = StretchAlpha), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Dim(stretch.title)
        Text(
            (if (gained) "−" else "+") + fixed(abs(stretch.seconds), 2) + " s",
            color = if (gained) c.gain else c.text,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Both speeds through the corner (UI-332 B): yours solid in the accent colour, the target dashed. */
@Composable
private fun SpeedChart(speeds: ChainSpeeds) {
    val c = TrackTheme.colors
    val accent = MaterialTheme.colorScheme.primary
    val all = speeds.yours + speeds.target
    if (all.size < 2) return
    Column(Modifier.testTag(ChainChartTag)) {
        Canvas(Modifier.fillMaxWidth().height(110.dp)) {
            val lo = all.minOf { it.kmh } - ChartPadKmh
            val hi = all.maxOf { it.kmh } + ChartPadKmh
            val perMeter = size.width / speeds.meters.toFloat()
            val perKmh = size.height / (hi - lo).toFloat()
            fun x(m: Double) = m.toFloat() * perMeter
            fun y(kmh: Double) = size.height - (kmh - lo).toFloat() * perKmh
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
            val marks = with(speeds) { listOfNotNull(brakeMeters, apexMeters, throttleMeters, cornerEndMeters) }
            marks.forEach { m ->
                drawLine(c.line, Offset(x(m), 0f), Offset(x(m), size.height), 1.dp.toPx(), pathEffect = dash)
            }
            speeds.behindMeters?.let { m ->
                drawLine(c.warning, Offset(x(m), 0f), Offset(x(m), size.height), 2.dp.toPx())
            }
            val dashed = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
            speedLine(speeds.target, c.textDim, ::x, ::y, dashed)
            speedLine(speeds.yours, accent, ::x, ::y, null)
        }
        MarkLetters(speeds)
        Dim(ChainUi.ChartKey)
    }
}

/** B, A, T and E under the chart: where the target brakes, is slowest, is back on the throttle; the corner's end. */
@Composable
private fun MarkLetters(speeds: ChainSpeeds) {
    val marks = listOf(
        "B" to speeds.brakeMeters,
        "A" to speeds.apexMeters,
        "T" to speeds.throttleMeters,
        "E" to speeds.cornerEndMeters,
    )
    Box(Modifier.fillMaxWidth().height(16.dp)) {
        for ((letter, m) in marks) {
            if (m == null) continue
            // -1 is the left edge, 1 the right.
            val bias = (m / speeds.meters).toFloat().coerceIn(0f, 1f) * 2f - 1f
            Text(
                letter,
                Modifier.align(BiasAlignment(bias, -1f)),
                color = TrackTheme.colors.textDim,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

private fun DrawScope.speedLine(
    dots: List<ChainSpeed>,
    color: Color,
    x: (Double) -> Float,
    y: (Double) -> Float,
    effect: PathEffect?,
) {
    if (dots.size < 2) return
    val path = Path()
    dots.forEachIndexed { i, d ->
        if (i == 0) path.moveTo(x(d.meters), y(d.kmh)) else path.lineTo(x(d.meters), y(d.kmh))
    }
    drawPath(path, color, style = Stroke(2.2.dp.toPx(), join = StrokeJoin.Round, pathEffect = effect))
}

private const val ChartPadKmh = 3.0
private const val StretchAlpha = 0.45f
