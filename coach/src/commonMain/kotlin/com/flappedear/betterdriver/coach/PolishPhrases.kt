package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.steering.SteerAdvice
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What the coach says in Polish (FBBD-245): the same phrases as [Phrases], with the same numbers, in
 * the same order, worded as Arek picked on the UI review page, round 24: corners 1 to 10 by their
 * number nouns, "Trójka" (UI-97 B), short phrases with the change and its unit (FBBD-502): "Trójka,
 * hamuj 10 metrów później", "Trójka, szybciej w apeksie o 5 kilometrów na godzinę"; the brake point
 * only when counted to the corner's start: "Trójka, hamuj 10 metrów później, 100 przed zakrętem"; lap
 * times as bare numbers, "1, 32, 4" (UI-99 B, his note
 * "Jeden, trzydzieści dwa, cztery"). Numbers stay digits, so text-to-speech says them in Polish and
 * the pre-rendered clips ([CueClips]) join them from parts: 150 as "100" "50" ("sto pięćdziesiąt").
 */
@Suppress("TooManyFunctions", "CyclomaticComplexMethod") // Each phrase with its few forms.
object PolishPhrases : PhraseBook {
    override fun words(a: Advice): String = when (a) {
        is Advice.BrakeLater -> when {
            !a.precise -> "hamuj trochę później"
            else -> "hamuj ${a.meters} ${metres(a.meters)} później" + beforeTurn(a.at)
        }
        is Advice.BrakeEarlier -> when {
            a.precise && a.meters != null -> "hamuj ${a.meters} ${metres(a.meters)} wcześniej" + beforeTurn(a.at)
            else -> "hamuj wcześniej"
        }
        // Arek's words (FBBD-502): "szybciej w apeksie o 10 km/h"; the apex speed itself stays on the line.
        is Advice.CarrySpeed -> when {
            !a.precise -> "trochę więcej prędkości"
            else -> "szybciej w apeksie o ${a.kmh} ${kilometres(a.kmh)} na godzinę"
        }
        // UI-168 B, UI-169 C: "Jedynka, ciaśniej w apeksie", "Jedynka, gaz 5 metrów za apeksem".
        is Advice.Line -> if (a.tighterMeters >= 0) "ciaśniej w apeksie" else "szerzej w apeksie"
        is Advice.Throttle -> {
            val after = a.afterApex
            when {
                !a.precise || after == null -> if (a.earlierMeters >= 0) "gaz wcześniej" else "gaz później"
                after == 0 -> "gaz w apeksie"
                after > 0 -> "gaz $after ${metres(after)} za apeksem"
                else -> "gaz ${-after} ${metres(-after)} przed apeksem"
            }
        }
        // Round 54 (FBBD-321): UI-270 B "Szóstka, uciekł przód, wolniej na wejściu", UI-271 B, UI-272 A.
        is Advice.Steer -> when (val w = a.what) {
            SteerAdvice.Less -> "uciekł przód, wolniej na wejściu"
            SteerAdvice.More -> "szeroko, mocniej skręć"
            SteerAdvice.Smoother -> "jeden płynny ruch"
            SteerAdvice.Oversteer -> "uciekł tył, łagodniej z gazem"
            is SteerAdvice.OpenEarlier ->
                if (a.precise) "prostuj ${w.meters} ${metres(w.meters)} wcześniej" else "prostuj wcześniej"
        }
        // Round 56 (FBBD-326): UI-279 A "Siódemka, hamuj 10 metrów później, dwójka".
        is Advice.Gear -> gearWord(a.gear)
        // Ćwiczenie trenera (FBBD-418).
        is Advice.BrakeToThrottle -> "z hamulca na gaz"
    }

    /** ", 100 przed zakrętem": the brake point counted to the corner's start, when there is one (FBBD-242). */
    private fun beforeTurn(at: Int?): String = at?.let { ", $it przed zakrętem" } ?: ""

    private fun gearWord(gear: Int): String =
        listOf("jedynka", "dwójka", "trójka", "czwórka", "piątka", "szóstka").getOrElse(gear - 1) { "bieg $gear" }

    override fun shortCorner(cue: Cue): String? {
        val a = cue.advice
        val change = when {
            a != null && cue.also != null -> words(shortChange(a) ?: a)
            // The apex speed with its unit is long to say: on a short straight, the braking that lost it.
            a is Advice.CarrySpeed && a.precise -> "hamuj lżej"
            else -> shortChange(a)?.let { words(it) }
        }
        val heard = cue.heardTurn
        if (change == null || heard == null) return null
        return "${turn(heard, cue.turnName)}, $change".takeIf { it != cue.text }
    }

    override fun line(a: Advice): String? = when {
        !a.precise -> null
        a is Advice.BrakeLater -> a.at?.let { "Hamuj $it m przed zakrętem · ${a.meters} m później" }
            ?: "Hamuj ${a.meters} m później"
        a is Advice.BrakeEarlier && a.meters != null ->
            a.at?.let { "Hamuj $it m przed zakrętem · ${a.meters} m wcześniej" } ?: "Hamuj ${a.meters} m wcześniej"
        a is Advice.CarrySpeed -> a.goalKmh?.let { "$it km/h w apeksie · ${a.kmh} km/h szybciej" }
            ?: "Szybciej w apeksie o ${a.kmh} km/h"
        a is Advice.Throttle && a.afterApex != null -> when {
            a.afterApex == 0 -> "Gaz w apeksie"
            a.afterApex > 0 -> "Gaz ${a.afterApex} m za apeksem"
            else -> "Gaz ${-a.afterApex} m przed apeksem"
        }
        a is Advice.Steer -> steerLine(a.what)
        a is Advice.Gear -> gearWord(a.gear).replaceFirstChar(Char::uppercase)
        else -> null
    }

    private fun steerLine(w: SteerAdvice): String = when (w) {
        SteerAdvice.Less -> "Uciekł przód · wolniej na wejściu"
        SteerAdvice.More -> "Szeroko · mocniej skręć"
        SteerAdvice.Smoother -> "Jeden płynny ruch"
        SteerAdvice.Oversteer -> "Uciekł tył · łagodniej z gazem"
        is SteerAdvice.OpenEarlier -> "Prostuj ${w.meters} m wcześniej"
    }

    override fun result(moved: List<Moved>, done: Boolean, gainSeconds: Double?): String {
        val what = what(moved)
        return when {
            !done -> "$what · jeszcze nie"
            gainSeconds == null -> "$what \u2713"
            else -> "$what \u2713 · ${signedSeconds(gainSeconds, comma = true)}"
        }
    }

    override fun quicker(moved: List<Moved>, ownWay: Boolean, gainSeconds: Double?): String =
        what(moved) + (if (ownWay) " · po swojemu \u2713" else " · jeszcze nie") +
            gainSeconds?.let { " · " + signedSeconds(it, comma = true) }.orEmpty()

    override fun untold(moved: List<Moved>): String = what(moved) + " · brak danych"

    override fun change(moved: Moved): String =
        moved.by?.let { movedBy(moved.advice, it) } ?: words(moved.advice).replaceFirstChar(Char::uppercase)

    private fun what(moved: List<Moved>) = moved.joinToString(" · ", transform = ::change)

    private fun movedBy(a: Advice, by: Double): String = when (a) {
        is Advice.Line -> "Apeks ${oneDecimal(abs(by), true)} m " + if (by >= 0) "ciaśniej" else "szerzej"
        is Advice.Throttle -> "Gaz ${abs(by).roundToInt()} m " + if (by >= 0) "wcześniej" else "później"
        is Advice.BrakeLater, is Advice.BrakeEarlier ->
            "Hamowanie ${abs(by).roundToInt()} m " + if (by >= 0) "później" else "wcześniej"
        is Advice.CarrySpeed -> "Apeks ${abs(by).roundToInt()} km/h " + if (by >= 0) "szybciej" else "wolniej"
        is Advice.Steer -> "Prostowanie ${abs(by).roundToInt()} m " + if (by >= 0) "wcześniej" else "później"
        is Advice.Gear -> "Na " + onGear(a.gear)
        is Advice.BrakeToThrottle -> "Gaz ${abs(by).roundToInt()} m " + if (by >= 0) "wcześniej" else "później"
    }

    /** "Dzisiaj, Dziewiątka, Jedynka, Czwórka" (UI-174 A); a corner the driver named by its name (FBBD-503). */
    override fun plan(turns: List<Int>, names: List<String?>): String =
        "Dzisiaj, " + turns.withIndex().joinToString(", ") { (i, n) -> turn(n, names.getOrNull(i)) }

    /** "Teraz, Ósemka" (FBBD-505). */
    override fun refocus(turns: List<Int>, names: List<String?>): String =
        "Teraz, " + turns.withIndex().joinToString(", ") { (i, n) -> turn(n, names.getOrNull(i)) }

    override fun refocusLine(turns: List<Int>): String = "Teraz: " + turns.joinToString(" \u00b7 ") { "T$it" }

    override fun planLine(turns: List<Int>, seconds: Double?): String =
        "Dzisiaj: " +
            (turns.map { "T$it" } + listOfNotNull(seconds?.let { "\u2248 ${oneDecimal(it, true)} s do znalezienia" }))
            .joinToString(" \u00b7 ")

    override fun praise(corner: Corner, praise: Praise): String = turn(corner) + ", " + when (praise) {
        Praise.Worked -> "to zadziałało"
        Praise.BestYet -> "najlepiej dotąd"
        Praise.OwnWay -> "szybciej po swojemu"
    }

    /** "1, 32, 4" ("jeden, trzydzieści dwa, cztery"); "Najlepsze okrążenie, ..." for a new best. */
    override fun lapTime(millis: Long, best: Boolean): String {
        val (minutes, seconds, tenth) = lapTimeParts(millis)
        val time = if (minutes > 0) "$minutes, $seconds, $tenth" else "${seconds.toInt()}, $tenth"
        return if (best) "Najlepsze okrążenie, $time" else time
    }

    /** "plus 3 dziesiąte, tracisz w Ósemce", "plus 1 sekunda", "równo z najlepszym" (FBBD-504). */
    override fun lapDelta(lapMillis: Long, deltaMillis: Long, lostIn: Corner?): String {
        val gap = when (val g = lapGap(deltaMillis)) {
            null -> return lapTime(lapMillis, best = false)
            LapGap.Level -> "równo z najlepszym"
            is LapGap.Tenths -> "plus ${g.n} " + plural(g.n, "dziesiąta", "dziesiąte", "dziesiątych")
            is LapGap.Seconds -> "plus ${g.n} " + plural(g.n, "sekunda", "sekundy", "sekund")
        }
        return if (lostIn == null) gap else "$gap, tracisz ${inTurn(lostIn)}"
    }

    /**
     * "w Ósemce" for corners 1 to 10, "w zakręcie 11" from 11 on; a corner the driver named (FBBD-503)
     * as "w zakręcie Remus", its name as given.
     */
    internal fun inTurn(corner: Corner): String {
        val n = corner.label
        val name = corner.name?.takeIf { it.isNotBlank() }
        return when {
            name != null -> "w zakręcie $name"
            n in 1..TurnNamesIn.size -> "w ${TurnNamesIn[n - 1]}"
            else -> "w zakręcie $n"
        }
    }

    private val TurnNamesIn = listOf(
        "Jedynce", "Dwójce", "Trójce", "Czwórce", "Piątce",
        "Szóstce", "Siódemce", "Ósemce", "Dziewiątce", "Dziesiątce",
    )

    /** 150 as "100" "50" ("sto pięćdziesiąt"), 200 as "200" ("dwieście"): the hundreds, then the rest. */
    override fun numberKeys(word: String): List<String> {
        val n = word.toIntOrNull()?.takeUnless { word.startsWith('0') }
        if (n == null || n !in (CueClips.MaxNumber + 1)..MaxSpokenNumber) return listOf(word)
        val rest = n % Hundred
        return listOf((n - rest).toString()) + if (rest == 0) emptyList() else listOf(rest.toString())
    }

    /** A whole hundred is one word ("sto", "dwieście"). */
    override fun numberWords(key: String): Long =
        if (key.all(Char::isDigit) && key.toInt() % Hundred == 0 && key.toInt() > 0) 1L else super.numberWords(key)

    /** "Jedynka" to "Dziesiątka" for corners 1 to 10, as drivers say them; "Zakręt 11" from 11 on. */
    override fun turn(n: Int) = TurnNames.getOrNull(n - 1)?.takeIf { n >= 1 } ?: "Zakręt $n"

    private val TurnNames = listOf(
        "Jedynka", "Dwójka", "Trójka", "Czwórka", "Piątka",
        "Szóstka", "Siódemka", "Ósemka", "Dziewiątka", "Dziesiątka",
    )

    /** "metr", "metry" or "metrów" after [n]: 1 metr, 2 to 4 metry (not 12 to 14), else metrów. */
    internal fun metres(n: Int?): String = n?.let { plural(it, "metr", "metry", "metrów") } ?: "metrów"

    /** [one] for 1, [few] for 2 to 4 (not 12 to 14), else [many]: "1 metr", "3 metry", "5 metrów". */
    private fun plural(n: Int, one: String, few: String, many: String): String = when {
        n == 1 -> one
        n % Ten in Few && n % Hundred !in Teens -> few
        else -> many
    }

    /** "kilometr", "kilometry" or "kilometrów" after [n], as [metres]. */
    internal fun kilometres(n: Int): String = "kilo" + metres(n)

    private const val Ten = 10
    private const val Hundred = 100
    private const val MaxSpokenNumber = 999
    private val Few = 2..4
    private val Teens = 12..14
}

/** The gears as "na dwójce" says them (FBBD-326). */
internal fun onGear(gear: Int): String = GearOn.getOrElse(gear - 1) { "biegu $gear" }

private val GearOn = listOf("jedynce", "dwójce", "trójce", "czwórce", "piątce", "szóstce")
