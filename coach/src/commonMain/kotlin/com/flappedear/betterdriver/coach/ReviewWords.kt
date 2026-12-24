package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.Confidence

/**
 * The words of the cue review (FBBD-99) in the language the cues were said in (FBBD-245, UI-100 B):
 * what a cue led to, how far it could be trusted, and the session's summary.
 */
@Suppress("TooManyFunctions") // One function per sentence of the review.
internal interface ReviewWords {
    /** Whether numbers take a decimal comma, as in Polish. */
    val comma: Boolean

    /** "12 cues", "1 cue". */
    fun cues(n: Int): String

    /** "No cues". */
    val noCues: String

    /** "4 of 7 done": cues carried out, of those that could be told (FBBD-530). */
    fun done(done: Int, judged: Int): String

    /** "5 of 8 corners faster" than before their cue. */
    fun faster(faster: Int, timed: Int): String

    /** "2 of 8 beat the target". */
    fun beatTarget(beat: Int, timed: Int): String

    /** Whether the cue was carried out: "Done", "Not done", "No data". */
    fun move(m: Move): String

    /** A cue whose corner was not driven again. */
    val noPass: String

    val lapTime: String
    val praise: String

    /** "High confidence". */
    fun confidence(c: Confidence): String

    /** A logged doubt's [code] in words. */
    fun doubt(code: String): String

    /** "Apex 58 km/h, " before the change. */
    fun apex(kmh: Int): String

    /** "Braked at 108 m, " before the change. */
    fun brakedAt(m: Int): String

    /** "3 more than before" or "3 less than before"; with [m], "8 m later than before" for a braking point. */
    fun moved(n: Int, m: Boolean): String

    /** Under the threshold: "at the same point as before" ([m]) or "same as before". */
    fun same(m: Boolean): String

    /** "Braked 9 m later", "Braked later" without [n]; [later] false for earlier; null [later] for the same point. */
    fun braked(later: Boolean?, n: Int?): String

    /** "4 m short of best" ([short]), "4 m past best", without [n] "short of best"; null [short] for at best. */
    fun toBestPoint(short: Boolean?, n: Int?): String

    /** "Minimum speed 3 km/h higher", without [n] "Minimum speed higher"; null [higher] for the same speed. */
    fun minSpeed(higher: Boolean?, n: Int?): String

    /** "2 km/h under best", "over best"; null [under] for at best. */
    fun toBestSpeed(under: Boolean?, n: Int?): String

    /**
     * "In second gear, third before", "In third gear, as before"; null [before] when not known, null
     * [gear] for "Gear: no data" (FBBD-556).
     */
    fun gear(gear: Int?, before: Int?): String

    /** Of an old session that logged only that the gear asked for, or a lower one, was used. */
    fun gearAtMost(gear: Int): String

    /**
     * Where he went back on throttle after the brake (FBBD-556): "Back on throttle 11 m earlier than
     * before, time between the pedals not measured", without [n] "earlier than before"; null [earlier]
     * for the same point.
     */
    fun backOnThrottle(earlier: Boolean?, n: Int?): String

    /** "Back on throttle: no data". */
    val throttleUnknown: String

    /**
     * The time off both pedals on the pass after the cue (FBBD-556): "0.12 s between the pedals, 1.10 s
     * before"; null [before] when the pass before the cue was not measured.
     */
    fun pedalGap(seconds: Double, before: Double?): String

    /** "before the cue", after "than" or "as". */
    val beforeCue: String

    /** "the target", with whose pass it is when not the driver's own (FBBD-505). */
    fun target(source: TargetSource?): String

    /** "Corner 0.12 s faster than before the cue", without [seconds] "Corner slower than the target". */
    fun corner(faster: Boolean, seconds: Double?, than: String): String

    /** "Corner as quick as the target, within 0.05 s". */
    fun level(seconds: Double, than: String): String

    /** The problem the cue named, on the next pass (FBBD-532). */
    val problemGone: String
    val problemPresent: String

    /** Gone, and the target beaten, without doing what the cue asked. */
    val ownWay: String

    /** "0.21 s faster than before the cue" ([worked]) or "than your best until then". */
    fun faster(seconds: Double, worked: Boolean): String

    companion object {
        fun of(language: CoachLanguage): ReviewWords = when (language) {
            CoachLanguage.English -> EnglishReview
            CoachLanguage.Polish -> PolishReview
        }
    }
}

@Suppress("TooManyFunctions") // One function per sentence of the review.
internal object EnglishReview : ReviewWords {
    override val comma = false

    override fun cues(n: Int) = if (n == 1) "1 cue" else "$n cues"

    override val noCues = "No cues"

    override fun done(done: Int, judged: Int) = "$done of $judged done"

    override fun faster(faster: Int, timed: Int) = "$faster of $timed corners faster"

    override fun beatTarget(beat: Int, timed: Int) = "$beat of $timed beat the target"

    override fun move(m: Move) = when (m) {
        Move.Done -> "Done"
        Move.NotDone -> "Not done"
        Move.NoData -> "No data"
    }

    override val noPass = "No pass after"
    override val lapTime = "Lap time"
    override val praise = "Praise"

    override fun confidence(c: Confidence) = "${c.label} confidence"

    override fun doubt(code: String) = CueDoubts.text(code)

    override fun apex(kmh: Int) = "Apex $kmh km/h, "

    override fun brakedAt(m: Int) = "Braked at $m m, "

    override fun moved(n: Int, m: Boolean): String {
        val (up, down) = if (m) "m later" to "m earlier" else "more" to "less"
        return if (n > 0) "$n $up than before" else "${-n} $down than before"
    }

    override fun same(m: Boolean) = if (m) "at the same point as before" else "same as before"

    override fun braked(later: Boolean?, n: Int?) = when (later) {
        null -> "Braked at the same point"
        true -> "Braked ${amount(n, "m")}later"
        false -> "Braked ${amount(n, "m")}earlier"
    }

    override fun toBestPoint(short: Boolean?, n: Int?) = when (short) {
        null -> "at the best point"
        true -> "${amount(n, "m")}short of best"
        false -> "${amount(n, "m")}past best"
    }

    override fun minSpeed(higher: Boolean?, n: Int?) = when (higher) {
        null -> "Same minimum speed"
        true -> "Minimum speed ${amount(n, "km/h")}higher"
        false -> "Minimum speed ${amount(n, "km/h")}lower"
    }

    override fun toBestSpeed(under: Boolean?, n: Int?) = when (under) {
        null -> "at best"
        true -> "${amount(n, "km/h")}under best"
        false -> "${amount(n, "km/h")}over best"
    }

    override fun gear(gear: Int?, before: Int?) = when {
        gear == null -> "Gear: no data"
        before == null -> "In ${Phrases.gearWord(gear)} gear"
        before == gear -> "In ${Phrases.gearWord(gear)} gear, as before"
        else -> "In ${Phrases.gearWord(gear)} gear, ${Phrases.gearWord(before)} before"
    }

    override fun gearAtMost(gear: Int) = "In ${Phrases.gearWord(gear)} gear or lower"

    override fun backOnThrottle(earlier: Boolean?, n: Int?) = "Back on throttle " + when (earlier) {
        null -> same(true)
        true -> "${amount(n, "m")}earlier than before"
        false -> "${amount(n, "m")}later than before"
    } + ", time between the pedals not measured"

    override val throttleUnknown = "Back on throttle: no data"

    override fun pedalGap(seconds: Double, before: Double?) =
        "${decimals(seconds, 2, comma)} s between the pedals" +
            before?.let { ", ${decimals(it, 2, comma)} s before" }.orEmpty()

    override val beforeCue = "before the cue"

    override fun target(source: TargetSource?) = "the target" + when (source) {
        TargetSource.Ideal -> " (your theoretical best)"
        TargetSource.Rival -> " (the faster driver's lap)"
        TargetSource.Own, null -> ""
    }

    override fun corner(faster: Boolean, seconds: Double?, than: String) =
        "Corner " + seconds?.let { decimals(it, 2, comma) + " s " }.orEmpty() +
            (if (faster) "faster" else "slower") + " than $than"

    override fun level(seconds: Double, than: String) =
        "Corner as quick as $than, within ${decimals(seconds, 2, comma)} s"

    override val problemGone = "Problem gone"
    override val problemPresent = "Problem still there"
    override val ownWay = "Problem gone, solved your own way"

    override fun faster(seconds: Double, worked: Boolean) =
        "${decimals(seconds, 2, comma)} s faster than " + if (worked) "before the cue" else "your best until then"

    /** "9 m " with a number, nothing without: the sentence reads the same either way. */
    private fun amount(n: Int?, unit: String) = if (n != null) "$n $unit " else ""
}

/** The review in Polish, with a decimal comma: "Hamowanie na 108 m, 8 m później niż poprzednio · zysk 0,12 s". */
@Suppress("TooManyFunctions") // One function per sentence of the review.
internal object PolishReview : ReviewWords {
    override val comma = true

    override fun cues(n: Int) = "$n " + plural(n, "wskazówka", "wskazówki", "wskazówek")

    override val noCues = "Brak wskazówek"

    override fun done(done: Int, judged: Int) = "wykonane $done z $judged"

    override fun faster(faster: Int, timed: Int) = "zakręt szybciej $faster z $timed"

    override fun beatTarget(beat: Int, timed: Int) = "cel pobity $beat z $timed"

    override fun move(m: Move) = when (m) {
        Move.Done -> "Zrobione"
        Move.NotDone -> "Nie zrobione"
        Move.NoData -> "Brak danych"
    }

    override val noPass = "Nie sprawdzono"
    override val lapTime = "Czas okrążenia"
    override val praise = "Pochwała"

    override fun confidence(c: Confidence) = "Pewność " + when (c) {
        Confidence.HIGH -> "wysoka"
        Confidence.MEDIUM -> "średnia"
        Confidence.LOW -> "niska"
    }

    override fun doubt(code: String) = when (code) {
        CueDoubts.GNSS_GAP -> "brak pozycji w zakręcie"
        CueDoubts.VERY_LOW_SPEED -> "prawie zatrzymanie w zakręcie"
        CueDoubts.WEAK_INTERPOLATION -> "pozycje daleko od siebie"
        CueDoubts.SPEED_NOT_MEASURED -> "prędkość wyliczona z pozycji, nie zmierzona"
        CueDoubts.SPREAD -> "w granicach zwykłego rozrzutu między przejazdami"
        CueDoubts.FEW_PASSES -> "za mało przejazdów, by ocenić"
        CueDoubts.IMPROVING -> "wciąż szybciej z okrążenia na okrążenie"
        CueDoubts.IDENTITY -> "zakręt nie dopasowany do zakrętów toru"
        else -> code
    }

    override fun apex(kmh: Int) = "Apeks $kmh km/h, "

    override fun brakedAt(m: Int) = "Hamowanie na $m m, "

    override fun moved(n: Int, m: Boolean): String {
        val (up, down) = if (m) "m później" to "m wcześniej" else "więcej" to "mniej"
        return if (n > 0) "$n $up niż poprzednio" else "${-n} $down niż poprzednio"
    }

    override fun same(m: Boolean) = if (m) "w tym samym miejscu co poprzednio" else "tyle samo co poprzednio"

    override fun braked(later: Boolean?, n: Int?) = when (later) {
        null -> "Hamowanie w tym samym miejscu"
        true -> "Hamowanie ${amount(n, "m")}później"
        false -> "Hamowanie ${amount(n, "m")}wcześniej"
    }

    override fun toBestPoint(short: Boolean?, n: Int?) = when (short) {
        null -> "w najlepszym miejscu"
        true -> "${amount(n, "m")}przed najlepszym"
        false -> "${amount(n, "m")}za najlepszym"
    }

    override fun minSpeed(higher: Boolean?, n: Int?) = when (higher) {
        null -> "Ta sama prędkość minimalna"
        true -> "Prędkość minimalna wyższa${by(n, "km/h")}"
        false -> "Prędkość minimalna niższa${by(n, "km/h")}"
    }

    override fun toBestSpeed(under: Boolean?, n: Int?) = when (under) {
        null -> "równa najlepszej"
        true -> "${amount(n, "km/h")}poniżej najlepszej"
        false -> "${amount(n, "km/h")}powyżej najlepszej"
    }

    override fun gear(gear: Int?, before: Int?) = when {
        gear == null -> "Bieg: brak danych"
        before == null -> "Na ${onGear(gear)}"
        before == gear -> "Na ${onGear(gear)}, jak poprzednio"
        else -> "Na ${onGear(gear)}, poprzednio na ${onGear(before)}"
    }

    override fun gearAtMost(gear: Int) = "Na ${onGear(gear)} lub niższym biegu"

    override fun backOnThrottle(earlier: Boolean?, n: Int?) = "Powrót na gaz " + when (earlier) {
        null -> same(true)
        true -> "${amount(n, "m")}wcześniej niż poprzednio"
        false -> "${amount(n, "m")}później niż poprzednio"
    } + ", czas między pedałami niezmierzony"

    override val throttleUnknown = "Powrót na gaz: brak danych"

    override fun pedalGap(seconds: Double, before: Double?) =
        "${decimals(seconds, 2, comma)} s między pedałami" +
            before?.let { ", poprzednio ${decimals(it, 2, comma)} s" }.orEmpty()

    override val beforeCue = "przed wskazówką"

    override fun target(source: TargetSource?) = "cel" + when (source) {
        TargetSource.Ideal -> " (Twój teoretycznie najlepszy)"
        TargetSource.Rival -> " (okrążenie szybszego kierowcy)"
        TargetSource.Own, null -> ""
    }

    override fun corner(faster: Boolean, seconds: Double?, than: String) =
        "Zakręt " + seconds?.let { decimals(it, 2, comma) + " s " }.orEmpty() +
            (if (faster) "szybciej" else "wolniej") + " niż $than"

    override fun level(seconds: Double, than: String) =
        "Zakręt w czasie jak $than, różnica do ${decimals(seconds, 2, comma)} s"

    override val problemGone = "Problem zniknął"
    override val problemPresent = "Problem nadal widoczny"
    override val ownWay = "Problem zniknął, rozwiązany po swojemu"

    override fun faster(seconds: Double, worked: Boolean) =
        "${decimals(seconds, 2, comma)} s szybciej niż " + if (worked) "przed wskazówką" else "dotychczas najlepiej"

    private fun amount(n: Int?, unit: String) = if (n != null) "$n $unit " else ""

    private fun by(n: Int?, unit: String) = if (n != null) " o $n $unit" else ""

    /** 1 [one], 2 to 4 [few] (not 12 to 14), else [many]. */
    private fun plural(n: Int, one: String, few: String, many: String) = when {
        n == 1 -> one
        n % Ten in Few && n % Hundred !in Teens -> few
        else -> many
    }

    private const val Ten = 10
    private const val Hundred = 100
    private val Few = 2..4
    private val Teens = 12..14
}
