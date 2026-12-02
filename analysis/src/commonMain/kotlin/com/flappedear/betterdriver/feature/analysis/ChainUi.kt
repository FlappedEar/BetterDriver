package com.flappedear.betterdriver.feature.analysis

import com.flappedear.betterdriver.analysis.line.ChainLink
import com.flappedear.betterdriver.analysis.line.ChainRole
import com.flappedear.betterdriver.analysis.line.ChainSpeeds
import com.flappedear.betterdriver.analysis.line.ChainStep
import com.flappedear.betterdriver.analysis.line.ChainStretchName
import com.flappedear.betterdriver.analysis.line.ChainThresholds
import com.flappedear.betterdriver.analysis.line.ExitChain
import com.flappedear.betterdriver.format.fixed
import kotlin.math.abs
import kotlin.math.roundToInt

// Common Kotlin: why a corner's exit was slow (FBBD-518), in the corner's card on the Map tab
// (UI-330 A) as steps top to bottom (UI-331 A) with both speeds through the corner (UI-332 B), for
// the session's typical lap (UI-333 A). Android and iOS draw the same words.

/** One step of the chain as the card says it: "Brake", "14 m earlier", and its [role]. */
data class ChainStepUi(val title: String, val value: String, val role: ChainRole)

/** Time lost over one stretch, positive lost: "Braking in", 0.29 s. */
data class ChainStretchUi(val title: String, val seconds: Double)

/** The chain of one corner as the card shows it. */
data class ChainUi(
    /** The typical lap's time to find in the corner, every lap. */
    val gainSeconds: Double,
    val steps: List<ChainStepUi>,
    /** One sentence under the steps where the numbers need it; null without. */
    val note: String?,
    val stretches: List<ChainStretchUi>,
    val speeds: ChainSpeeds,
) {
    companion object {
        const val Title = "Why"
        const val Subtitle = "Your typical lap against your target."
        const val Key = "Orange: where the time starts to go. Red: what follows from it."
        const val ChartKey = "Yours solid, target dashed · B brake · A slowest · T throttle · E corner end"
    }
}

/** [chain] in words (UI-331 A); [thresholds] say what counts as "as the target". */
fun chainUi(chain: ExitChain, thresholds: ChainThresholds = ChainThresholds()): ChainUi {
    val words = ChainWords(thresholds)
    return ChainUi(
        gainSeconds = chain.gainSeconds,
        steps = chain.steps.map { ChainStepUi(stepTitle(it.link), words.value(it), it.role) },
        note = when {
            chain.origin == ChainLink.Exit ->
                "Back on the throttle no later than your target and still slower out: not the pedals. " +
                    "Compare the line on the exit."
            chain.origin == null -> "Your typical lap is not behind your target at any one step here."
            else -> null
        },
        // Only where they add up to about the corner's time: two numbers that disagree say nothing.
        stretches = chain.stretches
            .takeIf { st -> chain.gainSeconds > 0.0 && st.sumOf { it.seconds } / chain.gainSeconds in AddsUp }
            ?.map { ChainStretchUi(stretchTitle(it.name), it.seconds) }.orEmpty(),
        speeds = chain.speeds,
    )
}

private fun stepTitle(link: ChainLink) = when (link) {
    ChainLink.Brake -> "Brake"
    ChainLink.Apex -> "Slowest point"
    ChainLink.Wheel -> "Wheel opens"
    ChainLink.Throttle -> "Throttle"
    ChainLink.Gear -> "Gear"
    ChainLink.Exit -> "Corner exit"
    ChainLink.Straight -> "End of straight"
}

private fun stretchTitle(name: ChainStretchName) = when (name) {
    ChainStretchName.Entry -> "Braking in"
    ChainStretchName.Exit -> "Exit"
    ChainStretchName.Straight -> "Straight"
}

private class ChainWords(private val t: ChainThresholds) {
    fun value(s: ChainStep): String = when (s.link) {
        ChainLink.Brake, ChainLink.Wheel -> place(s.meters) ?: AsTarget
        ChainLink.Apex -> {
            val fast = speed(s.kmh)
            val where = place(s.meters)
            both(fast ?: "as fast".takeIf { where != null }, where ?: "same place".takeIf { fast != null })
        }
        ChainLink.Throttle -> {
            val back = place(s.meters)
            val full = place(s.fullThrottleMeters)?.let { "full $it" }
            both(back ?: "same place".takeIf { full != null }, full)
        }
        ChainLink.Gear -> {
            val g = s.gear?.let(::ordinal)
            val target = s.targetGear?.let(::ordinal)
            if (s.gear == s.targetGear) "$g, as target" else "$g, target $target"
        }
        ChainLink.Exit, ChainLink.Straight -> speed(s.kmh) ?: AsTarget
    }

    private fun both(a: String?, b: String?) = listOfNotNull(a, b).joinToString(" · ").ifEmpty { AsTarget }

    /** "14 m earlier" or "6 m later"; null within the threshold or without the place. */
    private fun place(m: Double?): String? {
        if (m == null || abs(m) < t.placeMeters) return null
        return "${abs(m).roundToInt()} m ${if (m > 0) "later" else "earlier"}"
    }

    /** "4.3 km/h slower" or "2.9 km/h faster"; null within the threshold or without the speed. */
    private fun speed(kmh: Double?): String? {
        if (kmh == null || abs(kmh) < t.speedKmh) return null
        return "${fixed(abs(kmh), 1)} km/h ${if (kmh > 0) "faster" else "slower"}"
    }
}

private const val AsTarget = "as target"

/** The stretches' sum against the corner's time to find, as the chain scales them. */
private val AddsUp = 0.95..1.05

private fun ordinal(n: Int) = n.toString() + (listOf("st", "nd", "rd").getOrNull(n - 1) ?: "th")
