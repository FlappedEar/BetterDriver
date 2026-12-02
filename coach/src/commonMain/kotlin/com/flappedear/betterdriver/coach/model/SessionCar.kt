package com.flappedear.betterdriver.coach.model

import com.flappedear.betterdriver.analysis.capability.Axis
import com.flappedear.betterdriver.analysis.capability.CapabilityModel
import com.flappedear.betterdriver.analysis.capability.CarSamples
import com.flappedear.betterdriver.analysis.capability.Conditions
import com.flappedear.betterdriver.analysis.capability.estimateCapability
import com.flappedear.betterdriver.analysis.capability.limit
import com.flappedear.betterdriver.analysis.data.StandardGravity
import com.flappedear.betterdriver.analysis.sim.DrivenSamples
import com.flappedear.betterdriver.analysis.sim.GgvBand
import com.flappedear.betterdriver.analysis.sim.GgvEnvelope
import com.flappedear.betterdriver.analysis.sim.GgvLimit
import com.flappedear.betterdriver.analysis.sim.LimitBasis
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * The car model of one session as it grows (FBBD-512, FBBD-514): each lap's drive adds its
 * manoeuvres to the capability model of the conditions it was driven in, and the model line plans
 * with what that has shown so far. Position and speed are all it needs: without pedals, slowing
 * is slowing as seen, not braking at the limit, and the model says so.
 *
 * The car is known once turning both ways has reached a plateau ([CapabilityModel.atLimit]): a calm
 * lap shows no grip, and nothing is advised on it. A limit never shown at a speed is taken from
 * the nearest speed where it was; a side limit shown by fewer than [WellUsed] manoeuvres at a speed
 * is taken from the nearest well-used speed when that is higher, since it is what was asked of the
 * car there and not what it can do.
 *
 * Called from the model's worker, one lap after another; never from two threads at once.
 */
class SessionCar(
    private val sessionId: String,
    private val startUtcMillis: Long,
    private val conditions: () -> Conditions,
) : CarModelSource {
    private var model: CapabilityModel? = null
    private var seenSeconds = Double.NEGATIVE_INFINITY
    private var parts = 0

    /** The capability model so far, for the session's record. */
    val capability: CapabilityModel? get() = model

    override fun from(samples: DrivenSamples): CarModel? {
        val now = conditions()
        if (model?.conditions?.key != now.key) model = null
        val from = (0 until samples.size).firstOrNull { samples.t[it] > seenSeconds }
        if (from != null && samples.size - from >= MinSamples) {
            seenSeconds = samples.t[samples.size - 1]
            val part = "$sessionId#${parts++}"
            val lap = estimateCapability(carSamples(samples, from), now, part, startUtcMillis, laps = 1)
            model = model?.merged(lap) ?: lap
        }
        return model?.let(::carModel)
    }

    private companion object {
        /** Fewer new samples than this are no lap. */
        const val MinSamples = 50
    }
}

/** [model] as the model line plans with it. */
internal fun carModel(model: CapabilityModel): CarModel {
    val envelope = planned(model.envelope)
    val known = envelope != null && model.atLimit(Axis.Left) && model.atLimit(Axis.Right)
    return CarModel(envelope ?: model.envelope, version(envelope ?: model.envelope), known)
}

/** [envelope] with every gap filled from the nearest speed that has the limit; null when an axis has none at all. */
private fun planned(envelope: GgvEnvelope): GgvEnvelope? {
    val bands = envelope.bands
    val axes = listOf(Axis.Brake, Axis.Drive, Axis.Left, Axis.Right).map { axis ->
        filled(bands.map { it.limit(axis) }, side = axis == Axis.Left || axis == Axis.Right)
    }
    if (axes.any { it == null }) return null
    val by = axes.map { it.orEmpty() }
    return envelope.copy(
        bands = bands.indices.map { GgvBand(bands[it].speedKmh, by[0][it], by[1][it], by[2][it], by[BandRight][it]) },
    )
}

private fun shown(limit: GgvLimit) = limit.basis != LimitBasis.Unknown

private fun wellUsed(limit: GgvLimit) = shown(limit) && limit.manoeuvres >= WellUsed

/**
 * One axis's [limits] by speed band with the gaps filled: a band never shown takes the nearest
 * shown one's, and on a [side] axis a band shown by few manoeuvres takes the nearest well-used
 * one's when that is higher. Null when no band has shown the axis at all.
 */
private fun filled(limits: List<GgvLimit>, side: Boolean): List<GgvLimit>? {
    fun nearest(i: Int, ok: (GgvLimit) -> Boolean) =
        limits.indices.filter { ok(limits[it]) }.minByOrNull { abs(it - i) }?.let { limits[it] }
    if (limits.none(::shown)) return null
    return limits.indices.map { i ->
        val own = limits[i]
        val borrowed = nearest(i, ::shown)?.copy(basis = LimitBasis.Assumed, manoeuvres = 0)
        val known = if (shown(own)) own else borrowed ?: own
        val used = nearest(i, ::wellUsed)?.takeIf { side && !wellUsed(own) && it.g > known.g }
        used?.copy(basis = LimitBasis.Assumed) ?: known
    }
}

/** A name for [envelope]'s limits to a twentieth of a g: a car that differs by less is the same car to a target. */
private fun version(envelope: GgvEnvelope): String {
    val text = envelope.bands.joinToString("|") { b ->
        "${b.speedKmh.roundToInt()}:" + b.limits.joinToString(",") { (it.g / VersionStepG).roundToInt().toString() }
    }
    return "car-" + text.hashCode().toUInt().toString(HexRadix)
}

/** The drive from sample [from] on as the capability model reads it: speed, and its change along and across the car. */
internal fun carSamples(samples: DrivenSamples, from: Int): CarSamples {
    val n = samples.size - from
    val t = DoubleArray(n) { samples.t[from + it] }
    val v = DoubleArray(n) { samples.speedMps[from + it] }
    // Over about 0.4 s either side: a fix's own error is then a small share of the way driven.
    val step = if (n > 1) (t[n - 1] - t[0]) / (n - 1) else 1.0
    val reach = (HalfWindowSeconds / step).roundToInt().coerceAtLeast(1)
    fun heading(i: Int): Double {
        val a = (i - reach).coerceAtLeast(0) + from
        val b = (i + reach).coerceAtMost(n - 1) + from
        return atan2(samples.y[b] - samples.y[a], samples.x[b] - samples.x[a])
    }
    val headings = DoubleArray(n, ::heading)
    fun rate(of: DoubleArray, i: Int, turn: Boolean): Double {
        val a = (i - reach).coerceAtLeast(0)
        val b = (i + reach).coerceAtMost(n - 1)
        var change = of[b] - of[a]
        // A turn through north-west to south-west is a small one, not nearly a whole circle.
        if (turn) change = (change + PI + 2 * PI) % (2 * PI) - PI
        return if (t[b] > t[a]) change / (t[b] - t[a]) else Double.NaN
    }
    return CarSamples(
        timeSeconds = t,
        speedMps = v,
        longitudinalG = DoubleArray(n) { rate(v, it, turn = false) / StandardGravity },
        lateralG = DoubleArray(n) { v[it] * rate(headings, it, turn = true) / StandardGravity },
    )
}

/** A side limit from fewer manoeuvres than this at a speed is what was asked there, not what the car can do. */
private const val WellUsed = 10

/** The right side limit, fourth of a band's four. */
private const val BandRight = 3

private const val VersionStepG = 0.05
private const val HalfWindowSeconds = 0.4
private const val HexRadix = 16
