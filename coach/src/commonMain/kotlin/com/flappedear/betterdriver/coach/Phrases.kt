package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.format.fixed
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import kotlin.math.roundToInt

/**
 * What the coach says, in one language (FBBD-245): every phrase of a cue, the coach line on the track
 * screen, and how long a phrase takes to say. [Phrases] is English, [PolishPhrases] Polish.
 */
@Suppress("TooManyFunctions") // One phrase for each thing the coach says or shows.
interface PhraseBook {
    /** A corner cue: the corner, then [advice], then [also] when there is a second thing to change (UI-170 B). */
    fun corner(corner: Corner, advice: Advice, also: Advice? = null): String =
        turn(corner) + ", " + listOfNotNull(advice, also).joinToString(", ") { words(it) }

    /** How a corner is said: "Turn 3". */
    fun turn(n: Int): String

    /**
     * How [corner] is said (FBBD-503): the name the driver gave it ("Remus"), else its track corner
     * number ("Turn 3"). A name has no pre-rendered clip, so a cue with one is said by live text-to-speech.
     */
    fun turn(corner: Corner): String = turn(corner.label, corner.name)

    /** Corner [n], or [name] when the driver gave it one (FBBD-503). */
    fun turn(n: Int, name: String?): String = name?.takeIf { it.isNotBlank() } ?: turn(n)

    /** The words of [a] in a corner cue: "brake 10 metres later", "tighter at the apex". */
    fun words(a: Advice): String

    /**
     * What a pass did after a cue, for the coach line (UI-173 A): what it moved, against the pass
     * before the cue ([moved], by null when the numbers are not trusted: the advice's words), then
     * whether it did what was asked and the time it gave ([gainSeconds], positive faster; null to
     * leave it out): "Apex 1.8 m tighter ✓ · −0.09 s", "Apex 0.4 m tighter · not yet".
     */
    fun result(moved: List<Moved>, done: Boolean, gainSeconds: Double?): String

    /**
     * [result] of a cue not carried out whose pass beat the target all the same (FBBD-532), with the
     * time it gave: "Braked 2 m earlier · your way ✓ · −0.60 s" when the problem was gone ([ownWay]),
     * else "Braked 2 m earlier · not yet · −0.60 s".
     */
    fun quicker(moved: List<Moved>, ownWay: Boolean, gainSeconds: Double?): String

    /** [result] of a cue the pass cannot tell about, a reading missing (FBBD-532): "Throttle earlier · no data". */
    fun untold(moved: List<Moved>): String

    /** What the pass did for one part of a cue: "Throttle 4 m earlier", or the advice's words without a number. */
    fun change(moved: Moved): String

    /**
     * The out-lap cue (UI-174 A): "Today, turns 9, 1 and 4". [names] are the driver's names of those
     * corners, in the same order, null for one without (FBBD-503).
     */
    fun plan(turns: List<Int>, names: List<String?>): String

    /** [plan] of corners none of which the driver named. */
    fun plan(turns: List<Int>): String = plan(turns, emptyList())

    /** Its coach line: "Today: T9 · T1 · T4 · ≈ 1.0 s to find"; [seconds] null when not known. */
    fun planLine(turns: List<Int>, seconds: Double?): String

    /**
     * The corners that came into the focus (FBBD-505): "Now, Turn 8"; "Now, turns 8 and 3". [names] as
     * for [plan] (FBBD-503).
     */
    fun refocus(turns: List<Int>, names: List<String?>): String

    /** [refocus] of corners none of which the driver named. */
    fun refocus(turns: List<Int>): String = refocus(turns, emptyList())

    /** Its coach line: "Now: T8 · T3". */
    fun refocusLine(turns: List<Int>): String

    /** [cue] without its brake point, for a straight too short for the whole cue (FBBD-502); null if no shorter. */
    fun shortCorner(cue: Cue): String?

    /** The coach line on the track screen for advice with its target; null if the line is the words said. */
    fun line(a: Advice): String?

    fun praise(corner: Corner, praise: Praise): String

    fun lapTime(millis: Long, best: Boolean): String

    /**
     * A lap slower than the best (FBBD-504): how much slower, [deltaMillis], and the corner it lost most
     * time in, [lostIn], when known: "plus 3 tenths, losing in Turn 8". The lap's own time
     * ([lapMillis], as [lapTime]) when the gap is too big to say this way.
     */
    fun lapDelta(lapMillis: Long, deltaMillis: Long, lostIn: Corner?): String

    /** The clips the number [word] is said from ([CueClips]): itself, or for 100 to 999 its parts. */
    fun numberKeys(word: String): List<String>

    /** How many words the number clip [key] is said as, for [durationMicros]. */
    fun numberWords(key: String): Long =
        if (key.all(Char::isDigit) && key.length >= 2 && key.toInt() > SpokenAsOneWord) 2L else 1L

    /**
     * About how long text-to-speech takes to say [text] at normal rate: a fixed start plus a time per
     * word, a number counted as the words it is said in. An estimate; the audio delay setting covers lag.
     */
    fun durationMicros(text: String): Long {
        val words = text.split(' ', ',').filter { it.isNotBlank() }.sumOf { w ->
            if (w.all(Char::isDigit)) numberKeys(w).sumOf(::numberWords) else 1L
        }
        return StartMicros + words * WordMicros
    }

    companion object {
        /** The phrases of [language]. */
        fun of(language: CoachLanguage): PhraseBook = when (language) {
            CoachLanguage.English -> Phrases
            CoachLanguage.Polish -> PolishPhrases
        }

        private const val SpokenAsOneWord = 20
        private const val StartMicros = 200_000L
        private const val WordMicros = 400_000L
    }
}

/**
 * What one part of a cue led to, for its result on the coach line (UI-173 A): the [advice] it was
 * for, and how far the pass after it moved that way from the pass before ([by]: metres tighter,
 * metres earlier on throttle, metres later braking, km/h more at the apex), null when not measured.
 */
data class Moved(val advice: Advice, val by: Double?)

/**
 * [a] without its brake point (FBBD-502), for a straight too short for the whole cue: the change
 * alone, "brake 10 metres later". Null when [a] has no brake point to leave out, or no numbers.
 */
internal fun shortChange(a: Advice?): Advice? = when {
    a == null || !a.precise -> null
    a is Advice.BrakeLater && a.at != null -> a.copy(at = null)
    a is Advice.BrakeEarlier && a.at != null && a.meters != null -> a.copy(at = null)
    else -> null
}

/** "−0.09 s" for time gained, "+0.05 s" for time lost, with [comma] as the decimal mark. */
internal fun signedSeconds(gainSeconds: Double, comma: Boolean): String {
    return (if (gainSeconds >= 0) "\u2212" else "+") + decimals(kotlin.math.abs(gainSeconds), 2, comma) + " s"
}

/** [n] to one decimal place, with [comma] as the decimal mark. */
internal fun oneDecimal(n: Double, comma: Boolean): String = decimals(n, 1, comma)

/** [n] to [digits] decimal places, with [comma] as the decimal mark. */
internal fun decimals(n: Double, digits: Int, comma: Boolean): String =
    fixed(n, digits).let { if (comma) it.replace('.', ',') else it }

/** A lap time in tenths, as minutes, zero-padded seconds and the tenth: 92 400 ms is (1, "32", 4). */
internal fun lapTimeParts(millis: Long): Triple<Long, String, Long> {
    val tenths = (millis + HalfTenth) / MillisPerTenth
    val seconds = (tenths % TenthsPerMinute / TenthsPerSecond).toString().padStart(2, '0')
    return Triple(tenths / TenthsPerMinute, seconds, tenths % TenthsPerSecond)
}

/**
 * How a lap [deltaMillis] slower than the best is said (FBBD-504): [LapGap.Level] under a twentieth,
 * [LapGap.Tenths] under a second, else [LapGap.Seconds] rounded; null from [MaxGapSeconds] on.
 */
internal fun lapGap(deltaMillis: Long): LapGap? {
    val tenths = (deltaMillis + HalfTenth) / MillisPerTenth
    val seconds = (deltaMillis + HalfSecond) / MillisPerSecond
    return when {
        tenths <= 0 -> LapGap.Level
        tenths < TenthsPerSecond -> LapGap.Tenths(tenths.toInt())
        seconds <= MaxGapSeconds -> LapGap.Seconds(seconds.toInt())
        else -> null
    }
}

/** A lap's gap to the best, as said (FBBD-504). */
internal sealed interface LapGap {
    data object Level : LapGap

    data class Tenths(val n: Int) : LapGap

    data class Seconds(val n: Int) : LapGap
}

private const val HalfSecond = 500L
private const val MillisPerSecond = 1_000L

/** A bigger gap (a lap in traffic, a spin) is said as the lap's time: numbers have clips up to 99. */
private const val MaxGapSeconds = 99L
private const val HalfTenth = 50L
private const val MillisPerTenth = 100L
private const val TenthsPerSecond = 10L
private const val TenthsPerMinute = 600L

/**
 * What the coach says in English (FBBD-97): short phrases, numbers allowed (Arek, FBBD-6) when the
 * evidence is strong enough for them (FBBD-177). Corners are named by the track's corner numbers
 * (FBBD-172), the ones the lap analysis shows.
 *
 * A corner cue says the change from the last pass with its unit (FBBD-502, Arek after the sim test
 * on 1 Dec 2026): "Turn 3, brake 10 metres later", "Turn 3, 5 kilometres an hour faster at the apex".
 * The brake point itself is said only when counted to the corner's start, which the driver can see
 * (FBBD-242): "Turn 3, brake 10 metres later, 100 before the turn"; never to the apex.
 * The line and the throttle (FBBD-307, round 43): "Turn 1, tighter at the apex" without a number
 * (UI-168 B), "Turn 1, throttle 5 metres after the apex", the target only (UI-169 C), and at most two in
 * one cue (UI-170 B): "Turn 1, tighter at the apex, throttle 5 metres after the apex". The hands on the
 * FR-S (FBBD-321, round 54): why first, then what to do (UI-270 B), "Turn 6, front slid, slower in";
 * straightening with the throttle (UI-271 B), "Turn 6, straighten 10 metres earlier, throttle 5
 * metres after the apex"; "one smooth turn" and "rear stepped out, gentler throttle" (UI-272 A). The gear (FBBD-326,
 * round 56) with the brake cue (UI-279 A): "Turn 7, brake 10 metres later, second".
 */
@Suppress("TooManyFunctions", "CyclomaticComplexMethod") // Each phrase with its few forms.
object Phrases : PhraseBook {
    override fun turn(n: Int) = "Turn $n"

    /** The advice part of a corner cue: "brake 10 metres later", "tighter at the apex" (UI-168 B). */
    override fun words(a: Advice): String = when (a) {
        is Advice.BrakeLater -> when {
            !a.precise -> "brake a little later"
            else -> "brake ${a.meters} ${metres(a.meters)} later" + beforeTurn(a.at)
        }
        is Advice.BrakeEarlier -> when {
            a.precise && a.meters != null -> "brake ${a.meters} ${metres(a.meters)} earlier" + beforeTurn(a.at)
            else -> "brake earlier"
        }
        // The apex speed to reach stays on the coach line ([line]); said, the change (FBBD-502).
        is Advice.CarrySpeed -> when {
            !a.precise -> "carry a little more speed"
            else -> "${a.kmh} ${kilometres(a.kmh)} an hour faster at the apex"
        }
        is Advice.Line -> if (a.tighterMeters >= 0) "tighter at the apex" else "wider at the apex"
        is Advice.Throttle -> {
            val after = a.afterApex
            when {
                !a.precise || after == null -> if (a.earlierMeters >= 0) "throttle earlier" else "throttle later"
                after == 0 -> "throttle at the apex"
                after > 0 -> "throttle $after ${metres(after)} after the apex"
                else -> "throttle ${-after} ${metres(-after)} before the apex"
            }
        }
        is Advice.Steer -> when (val w = a.what) {
            SteerAdvice.Less -> "front slid, slower in"
            SteerAdvice.More -> "ran wide, turn in more"
            SteerAdvice.Smoother -> "one smooth turn"
            SteerAdvice.Oversteer -> "rear stepped out, gentler throttle"
            is SteerAdvice.OpenEarlier ->
                if (a.precise) "straighten ${w.meters} ${metres(w.meters)} earlier" else "straighten earlier"
        }
        is Advice.Gear -> gearWord(a.gear)
        // The learning coach's exercise (FBBD-418).
        is Advice.BrakeToThrottle -> "brake to throttle"
    }

    /** ", 100 before the turn": the brake point counted to the corner's start, when there is one (FBBD-242). */
    private fun beforeTurn(at: Int?): String = at?.let { ", $it before the turn" } ?: ""

    private fun metres(n: Int) = if (n == 1) "metre" else "metres"

    private fun kilometres(n: Int) = if (n == 1) "kilometre" else "kilometres"

    /** The gear by its name (UI-279 A): "Turn 7, brake 10 metres later, second". */
    internal fun gearWord(gear: Int): String =
        listOf("first", "second", "third", "fourth", "fifth", "sixth").getOrElse(gear - 1) { "gear $gear" }

    /**
     * [cue] with its change only, for a straight too short for the whole cue: "Turn 3, brake 10
     * metres later" without ", 100 before the turn" (FBBD-502), "Turn 3, brake less" for the km/h
     * (apex speed lost at the same brake point: the braking scrubbed it; the engine first tries what the
     * data shows, [speedCause]); a cue with two things to change says the first alone (UI-170 B). Null
     * when the cue is already short.
     */
    override fun shortCorner(cue: Cue): String? {
        val a = cue.advice
        val change = when {
            a != null && cue.also != null -> words(shortChange(a) ?: a)
            // The apex speed with its unit is long to say: on a short straight, the braking that lost it.
            a is Advice.CarrySpeed && a.precise -> "brake less"
            else -> shortChange(a)?.let { words(it) }
        }
        val turn = cue.heardTurn
        if (change == null || turn == null) return null
        return "${turn(turn, cue.turnName)}, $change".takeIf { it != cue.text }
    }

    /**
     * The coach line on the track screen, with units (UI-87 C, UI-88 C, FBBD-502): "Brake 100 m before
     * the turn · 10 m later", "Brake 10 m later", "60 km/h at the apex · 5 km/h faster". Null for any
     * other advice, whose line is the spoken words.
     */
    override fun line(a: Advice): String? = when {
        !a.precise -> null
        a is Advice.BrakeLater -> a.at?.let { "Brake $it m before the turn · ${a.meters} m later" }
            ?: "Brake ${a.meters} m later"
        a is Advice.BrakeEarlier && a.meters != null ->
            a.at?.let { "Brake $it m before the turn · ${a.meters} m earlier" } ?: "Brake ${a.meters} m earlier"
        a is Advice.CarrySpeed -> a.goalKmh?.let { "$it km/h at the apex · ${a.kmh} km/h faster" }
            ?: "${a.kmh} km/h faster at the apex"
        a is Advice.Throttle && a.afterApex != null -> when {
            a.afterApex == 0 -> "Throttle at the apex"
            a.afterApex > 0 -> "Throttle ${a.afterApex} m after the apex"
            else -> "Throttle ${-a.afterApex} m before the apex"
        }
        a is Advice.Steer -> steerLine(a.what)
        a is Advice.Gear -> gearWord(a.gear).replaceFirstChar(Char::uppercase) + " gear"
        else -> null
    }

    /** The hands on the coach line (UI-270 B, UI-271 B, UI-272 A): "Front slid · slower in". */
    private fun steerLine(w: SteerAdvice): String = when (w) {
        SteerAdvice.Less -> "Front slid · slower in"
        SteerAdvice.More -> "Ran wide · turn in more"
        SteerAdvice.Smoother -> "One smooth turn"
        SteerAdvice.Oversteer -> "Rear stepped out · gentler throttle"
        is SteerAdvice.OpenEarlier -> "Straighten ${w.meters} m earlier"
    }

    override fun result(moved: List<Moved>, done: Boolean, gainSeconds: Double?): String {
        val what = what(moved)
        return when {
            !done -> "$what · not yet"
            gainSeconds == null -> "$what \u2713"
            else -> "$what \u2713 · ${signedSeconds(gainSeconds, comma = false)}"
        }
    }

    override fun quicker(moved: List<Moved>, ownWay: Boolean, gainSeconds: Double?): String =
        what(moved) + (if (ownWay) " · your way \u2713" else " · not yet") +
            gainSeconds?.let { " · " + signedSeconds(it, comma = false) }.orEmpty()

    override fun untold(moved: List<Moved>): String = what(moved) + " · no data"

    override fun change(moved: Moved): String =
        moved.by?.let { movedBy(moved.advice, it) } ?: words(moved.advice).replaceFirstChar(Char::uppercase)

    private fun what(moved: List<Moved>) = moved.joinToString(" · ", transform = ::change)

    private fun movedBy(a: Advice, by: Double): String = when (a) {
        is Advice.Line -> "Apex ${oneDecimal(kotlin.math.abs(by), false)} m " + if (by >= 0) "tighter" else "wider"
        is Advice.Throttle -> "Throttle ${kotlin.math.abs(by).roundToInt()} m " + if (by >= 0) "earlier" else "later"
        is Advice.BrakeLater, is Advice.BrakeEarlier ->
            "Braked ${kotlin.math.abs(by).roundToInt()} m " + if (by >= 0) "later" else "earlier"
        is Advice.CarrySpeed -> "Apex ${kotlin.math.abs(by).roundToInt()} km/h " + if (by >= 0) "faster" else "slower"
        is Advice.Steer -> "Straightened ${kotlin.math.abs(by).roundToInt()} m " + if (by >= 0) "earlier" else "later"
        is Advice.Gear -> "In ${gearWord(a.gear)}"
        is Advice.BrakeToThrottle ->
            "Throttle ${kotlin.math.abs(by).roundToInt()} m " + if (by >= 0) "earlier" else "later"
    }

    override fun plan(turns: List<Int>, names: List<String?>): String = when {
        // "Turn" as in a corner cue: one clip for both ([CueClips]).
        turns.size == 1 -> "Today, ${turn(turns[0], names.firstOrNull())}"
        names.all { it.isNullOrBlank() } ->
            "Today, turns " + turns.dropLast(1).joinToString(", ") + " and " + turns.last()
        // A named corner by its name, the others as "turn 4" (FBBD-503).
        else -> turns.mapIndexed { i, n -> names.getOrNull(i)?.takeIf { it.isNotBlank() } ?: "turn $n" }
            .let { "Today, " + it.dropLast(1).joinToString(", ") + " and " + it.last() }
    }

    /** Said as the out-lap plan is, "Now" for "Today". */
    override fun refocus(turns: List<Int>, names: List<String?>): String =
        "Now" + plan(turns, names).removePrefix("Today")

    override fun refocusLine(turns: List<Int>): String = "Now: " + turns.joinToString(" \u00b7 ") { "T$it" }

    override fun planLine(turns: List<Int>, seconds: Double?): String =
        "Today: " + (turns.map { "T$it" } + listOfNotNull(seconds?.let { "\u2248 ${oneDecimal(it, false)} s to find" }))
            .joinToString(" \u00b7 ")

    /** "Turn 3, that worked" or "Turn 3, best yet" (FBBD-243, UI-93 C). */
    override fun praise(corner: Corner, praise: Praise): String = turn(corner) + ", " + when (praise) {
        Praise.Worked -> "that worked"
        Praise.BestYet -> "best yet"
        Praise.OwnWay -> "faster your way"
    }

    /** "1 32 point 4", read by text-to-speech as "one thirty-two point four"; "Best lap, ..." for a new best. */
    override fun lapTime(millis: Long, best: Boolean): String {
        val (minutes, seconds, tenth) = lapTimeParts(millis)
        val time = if (minutes > 0) "$minutes $seconds point $tenth" else "${seconds.toInt()} point $tenth"
        return if (best) "Best lap, $time" else time
    }

    /** "plus 3 tenths, losing in Turn 8", "plus 1 second", "level with best" (FBBD-504). */
    override fun lapDelta(lapMillis: Long, deltaMillis: Long, lostIn: Corner?): String {
        val gap = when (val g = lapGap(deltaMillis)) {
            null -> return lapTime(lapMillis, best = false)
            LapGap.Level -> "level with best"
            is LapGap.Tenths -> "plus ${g.n} " + if (g.n == 1) "tenth" else "tenths"
            is LapGap.Seconds -> "plus ${g.n} " + if (g.n == 1) "second" else "seconds"
        }
        return if (lostIn == null) gap else "$gap, losing in ${turn(lostIn)}"
    }

    /** 150 as "1" "50" ("one fifty"), 105 as "1" "oh" "5", 200 as "2" "hundred" ([CueClips]). */
    override fun numberKeys(word: String): List<String> = CueClips.numberKeys(word)
}
