package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.recorder.Confidence
import com.flappedear.betterdriver.timing.live.Fix
import com.flappedear.betterdriver.timing.steering.SteerAdvice
import com.flappedear.betterdriver.timing.steering.SteeringPass
import kotlinx.serialization.Serializable

/**
 * One GNSS fix with the receiver's speed, on the session clock. [speedKmh] is null if the receiver gave none.
 * [ageMicros]: how long before [tMicros] the fix was taken, when known (FBBD-229: a RaceBox fix arrives
 * about 0.8 s after it was taken); by then the car is that much further on. [throttlePct]: the
 * accelerator pedal (or throttle) in percent from OBD at that time (FBBD-307), null without a recent one.
 */
data class CoachFix(
    val tMicros: Long,
    val lat: Double,
    val lon: Double,
    val speedKmh: Double? = null,
    val ageMicros: Long = 0,
    val throttlePct: Double? = null,
    /** The steering wheel in degrees, positive left (FBBD-321); null without a recent one. */
    val steerDeg: Double? = null,
    /** The engine speed (FBBD-326); null without a recent one. */
    val rpm: Double? = null,
) {
    fun toFix() = Fix(tMicros, lat, lon)
}

/** Which way a corner turns, from the heading before braking to the heading after the apex. */
@Serializable
enum class Turn { Left, Right, Straight }

/**
 * A braking corner of the reference lap (FBBD-96). Distances are metres along the reference path from
 * the start/finish line. Corners are numbered from 1 in lap order; only corners the driver brakes for
 * are listed, so [number] is the coach's own key for it. What the driver hears and reads is [turn]:
 * the number of the track's corner it is in (FBBD-172, [cornerId] is that corner's id), the same
 * number the lap analysis shows. A track without a corner identity yet has neither, and the coach's
 * own number is said.
 */
@Serializable
data class Corner(
    val number: Int,
    /** Where the reference lap starts braking: its last speed peak before the corner. */
    val brakeAt: Double,
    /** Where the reference lap is slowest. */
    val apexAt: Double,
    val entryKmh: Double,
    val minKmh: Double,
    val turn: Turn,
    /** The track's CornerId of the corner this braking corner is in (FBBD-172). */
    val cornerId: String? = null,
    /** The corner number the driver hears: the track corner's (FBBD-172). */
    val turnNumber: Int? = null,
    /**
     * Where the corner starts on the reference path: the start of its track corner (FBBD-172), the
     * point lap analysis measures braking to (FBBD-242). Null without a corner identity, for the
     * second braking corner of a chain, or for an apex on a straight.
     */
    val entryAt: Double? = null,
    /**
     * The car braked into it; false for a corner it only lifted for (FBBD-307), where [brakeAt] is
     * where the lift starts and the coach says nothing about braking.
     */
    val braked: Boolean = true,
    /**
     * The name the driver gave its track corner ([com.flappedear.betterdriver.timing.track.RevisionSegment.label],
     * FBBD-503), said instead of the number; null when the corner has none (most corners, every corner
     * of a track like Silesia Ring) or for the later braking corners of a named chain.
     */
    val name: String? = null,
) {
    /** The number said and shown for it: the track's corner number, else the coach's own. */
    val label: Int get() = turnNumber ?: number
}

/**
 * One drive through one corner, measured against the reference path (FBBD-96, FBBD-97). Distances are
 * metres along the reference path; [timeMicros] is the time across the corner's measuring window, so
 * passes of one corner compare directly.
 */
@Serializable
data class CornerPass(
    val corner: Int,
    val lap: Int,
    val brakeAt: Double,
    val apexAt: Double,
    val entryKmh: Double,
    val minKmh: Double,
    val timeMicros: Long,
    /**
     * The longest time without a new position across the window, entering and leaving it included
     * (FBBD-177); 0 when not known (a pass stored before it was measured).
     */
    val gapMicros: Long = 0,
    /** The usual (median) time between positions in the window; 0 when not known. */
    val intervalMicros: Long = 0,
    /** Every speed in the window came from the receiver, none worked out from positions. */
    val speedMeasured: Boolean = true,
    /**
     * Where the car was across the road at [apexAt] (FBBD-307): metres beside the reference path,
     * positive left of the direction of travel. Null when not measured (a pass stored before it was).
     */
    val apexOffsetMeters: Double? = null,
    /**
     * Where the throttle went back on (FBBD-307), metres along the reference path: the first rise of
     * the pedal to [PickupOnPct] after it was at or below [PickupOffPct], held for [PickupHoldMicros],
     * as the lap analysis reads it. Null without the pedal, without such a rise in the window, or for
     * a pass stored before it was measured.
     */
    val pickupAt: Double? = null,
    /**
     * The time from the start of the window to the corner's apex on the reference path ([Corner.apexAt]),
     * so the time lost before the apex and after it compare between passes (FBBD-307, UI-170 B); null
     * for a pass stored before it was measured.
     */
    val apexMicros: Long? = null,
    /**
     * What the hands did through the window (FBBD-321), from the car's steering angle; null without
     * it, at a corner without a turn, or for a pass stored before it was measured.
     */
    val steering: SteeringPass? = null,
    /**
     * As an aim, a braking point beyond his best (FBBD-312): the pass moved this many metres later,
     * so a step shorter than [BrakeToleranceMeters] is still asked for; 0 for a driven pass.
     */
    val plannedBrakeLaterMeters: Int = 0,
    /** The engine speed at the slowest point (FBBD-326); null without it, or in a pass stored before. */
    val apexRpm: Double? = null,
    /** As an aim, the gear the line plan asks for at the slowest point (FBBD-326); null for none. */
    val plannedGear: Int? = null,
)

/** How much the coach says (FBBD-27). */
enum class Verbosity {
    /** Nothing. */
    Off,

    /** Each timed lap's time, nothing about corners. */
    LapTimes,

    /** Cues only for three corners, those picked in the lap analysis first, then those losing most; lap times. */
    Focus,

    /** Cues for any corner, plus lap times. */
    Full,
}

/** How the coach voices its phrases (FBBD-48). */
enum class VoiceMode {
    /** Text-to-speech says each phrase as it is asked for. */
    Live,

    /** Every phrase's words and numbers are rendered to clips at coach start and joined when asked for. */
    PreRendered,
}

/** The language the coach speaks (FBBD-245): its phrases ([PhraseBook.of]) and the voice that says them. */
enum class CoachLanguage(val tag: String) {
    English("en"),
    Polish("pl"),
}

/** Coach settings, set in the app (FBBD-98). */
data class CoachSettings(
    val verbosity: Verbosity = Verbosity.Focus,
    /** Delay between asking for speech and hearing it, such as Bluetooth audio lag; 0 to 2 s. */
    val audioDelayMillis: Int = 0,
    /** Timed laps driven in this session before the first corner cue. */
    val learningLaps: Int = DefaultLearningLaps,
    /** How cues are voiced (FBBD-48): live text-to-speech, or clips rendered at coach start. */
    val voice: VoiceMode = VoiceMode.Live,
    /** The language cues are said in (FBBD-245). */
    val language: CoachLanguage = CoachLanguage.English,
    /** Which text-to-speech voice says the cues, and how fast (FBBD-240). */
    val speech: Speech = Speech(),
    /**
     * The model line says its one change (FBBD-516). Off until it is validated on a real track:
     * it then only records what it would have said. No screen sets it yet.
     */
    val modelVoice: Boolean = false,
) {
    init {
        require(audioDelayMillis in 0..MaxAudioDelayMillis) { "audio delay must be 0 to $MaxAudioDelayMillis ms" }
        require(learningLaps in 0..MaxLearningLaps) { "learning laps must be 0 to $MaxLearningLaps" }
    }

    companion object {
        const val DefaultLearningLaps = 3
        const val MaxLearningLaps = 10
        const val MaxAudioDelayMillis = 2_000
    }
}

/**
 * The coach's text-to-speech voice (FBBD-240, UI-90 A, UI-91 B): the engine voice named [voiceName],
 * or the engine's own voice of the coach's language when null or no longer installed, said at [rate]
 * times the normal speed and [pitch] times the normal pitch. [engine] is the speech engine's package
 * (FBBD-245, UI-101 A), null for the phone's default engine.
 */
data class Speech(
    val voiceName: String? = null,
    val rate: Float = 1f,
    val pitch: Float = 1f,
    val engine: String? = null,
) {
    init {
        require(rate in MinRate..MaxRate) { "speech rate must be $MinRate to $MaxRate" }
        require(pitch in MinPitch..MaxPitch) { "speech pitch must be $MinPitch to $MaxPitch" }
    }

    companion object {
        const val MinRate = 0.8f
        const val MaxRate = 1.5f
        const val MinPitch = 0.7f
        const val MaxPitch = 1.3f
    }
}

/**
 * What the coach asks for at one corner. Below High confidence (FBBD-177) it is said without its
 * numbers ([precise] false): "brake a little later", not "brake 10 metres later".
 *
 * Each carries the target as well as the change (FBBD-242, UI-87 C, UI-88 C): [BrakeLater.at] and
 * [BrakeEarlier.at] are where to brake, in metres before the corner's start ([brakeAnchor]; null at
 * a corner without a start, FBBD-502), and
 * [CarrySpeed.goalKmh] the apex speed to reach. Advice logged before FBBD-242 has no target (null).
 */
sealed interface Advice {
    /** Said with its numbers (High confidence). */
    val precise: Boolean

    /**
     * The learning coach's exercise (FBBD-418): from the brake straight to the throttle, no time off
     * both pedals between them. Has no number: "Turn 9, brake to throttle".
     */
    data class BrakeToThrottle(override val precise: Boolean = true) : Advice

    /** Braked earlier than the reference: brake [meters] later (a multiple of 5), at [at] m before the corner. */
    data class BrakeLater(val meters: Int, override val precise: Boolean = true, val at: Int? = null) : Advice

    /**
     * Braked later than the reference and lost speed at the apex: brake [meters] earlier, at [at] m
     * before the corner; both null in advice logged before FBBD-242.
     */
    data class BrakeEarlier(val meters: Int? = null, override val precise: Boolean = true, val at: Int? = null) : Advice

    /** Slower at the apex than the reference: carry [kmh] more, [goalKmh] at the apex. */
    data class CarrySpeed(val kmh: Int, override val precise: Boolean = true, val goalKmh: Int? = null) : Advice

    /**
     * Where to be at the apex (FBBD-307): the target was [tighterMeters] whole metres closer to the
     * inside of the corner (negative: wider), at a corner turning [turn]. Said without the number
     * (UI-168 B): "tighter at the apex".
     */
    data class Line(
        val tighterMeters: Int,
        override val precise: Boolean = true,
        val turn: Turn = Turn.Straight,
    ) : Advice

    /**
     * Where to go back on throttle (FBBD-307): the target did it [earlierMeters] earlier (negative:
     * later), [afterApex] metres after its apex (negative: before). Said by its target only (UI-169 C):
     * "throttle 5 after the apex"; null [afterApex] in advice without it.
     */
    data class Throttle(
        val earlierMeters: Int,
        override val precise: Boolean = true,
        val afterApex: Int? = null,
    ) : Advice

    /**
     * What to do with the hands (FBBD-321), from the FR-S's steering wheel against the target pass:
     * [what] the steering advice. Said with why first (UI-270 B): "front slid, slower in"; straightening
     * earlier goes with the throttle in one exit cue (UI-271 B); a corner in pieces and the rear
     * stepping out are said too (UI-272 A).
     */
    data class Steer(val what: SteerAdvice, override val precise: Boolean = true) : Advice

    /**
     * Which gear to be in at the corner (FBBD-326), from the line plan: the car pulls harder in
     * [gear] from the slowest point than in the one the last pass was in. Said with the brake cue
     * (UI-279 A): "Turn 7, brake 10 metres later, second"; Arek shifts with the paddles in M (UI-278 A).
     */
    data class Gear(val gear: Int, override val precise: Boolean = true) : Advice

    /** The same advice, said with its numbers only when [precise]. */
    fun withPrecision(precise: Boolean): Advice = when (this) {
        is BrakeLater -> copy(precise = precise)
        is BrakeEarlier -> copy(precise = precise)
        is CarrySpeed -> copy(precise = precise)
        is Line -> copy(precise = precise)
        is Throttle -> copy(precise = precise)
        is Steer -> copy(precise = precise)
        is Gear -> copy(precise = precise)
        is BrakeToThrottle -> copy(precise = precise)
    }

    /**
     * Where a brake cue's target was counted to, on the reference path: the brake point it asked for
     * from [before] plus its distance before the corner. Null for advice without a brake target.
     */
    fun brakeAnchor(before: CornerPass): Double? = when (this) {
        is BrakeLater -> at?.let { before.brakeAt + meters + it }
        is BrakeEarlier -> at?.let { at -> meters?.let { before.brakeAt - it + at } }
        is CarrySpeed, is Line, is Throttle, is Steer, is Gear, is BrakeToThrottle -> null
    }
}

/** Why a corner cue is not High confidence (FBBD-177): a short [code] for the log and its [text]. */
data class CueDoubt(val code: String, val cap: Confidence, val text: String)

/**
 * Why a cue was spoken. [Praise] (FBBD-243): a corner was done better. [Plan] (FBBD-307, UI-174 A):
 * on the out-lap, the corners the session works on. [Refocus] (FBBD-505): corners that came into the
 * focus for ones with nothing left to say.
 */
enum class CueKind { Corner, LapTime, Praise, Plan, Refocus }

/**
 * What a praise said (FBBD-243, UI-93 C): a cue at the corner [Worked] (“that worked”), or the corner
 * was driven faster than ever before ([BestYet], “best yet”). [OwnWay] (FBBD-532): faster than the target
 * without doing what the cue asked, and the problem it named gone (“faster your way”).
 */
enum class Praise { Worked, BestYet, OwnWay }

/**
 * One spoken cue (FBBD-97). [seq] counts the session's cues from 1. For a corner cue, [before] is the
 * last pass it was based on and [target] the best pass it aims at. For a praise (FBBD-243), [praise]
 * says which, [praised] is the pass praised and [before] the pass it beat: the one before the cue
 * that worked, or the fastest pass until then.
 */
data class Cue(
    val seq: Int,
    val tMicros: Long,
    val lap: Int,
    val kind: CueKind,
    val text: String,
    val corner: Int? = null,
    val advice: Advice? = null,
    val before: CornerPass? = null,
    val target: CornerPass? = null,
    /**
     * Metres from the car to where braking for the corner may start, when the cue was asked for
     * (FBBD-183): with the GNSS distance driven until its sound started, the margin it was heard with.
     */
    val zoneMeters: Double? = null,
    /** For a corner cue, the corner number said ([Corner.label]); null in cues logged before FBBD-172. */
    val turn: Int? = null,
    /** For a corner cue, the track's CornerId of the corner (FBBD-172), when the track has one. */
    val cornerId: String? = null,
    /**
     * For a corner cue, how far the evidence behind it can be trusted (FBBD-177): High says it with
     * numbers, Medium without; a Low one is never said. [doubts] say why it is not High.
     */
    val confidence: Confidence = Confidence.HIGH,
    val doubts: List<CueDoubt> = emptyList(),
    val praise: Praise? = null,
    val praised: CornerPass? = null,
    /** The language it was said in (FBBD-245); the cue review is written in it too (UI-100 B). */
    val language: CoachLanguage = CoachLanguage.English,
    /** For a corner cue, a second thing to change said in the same cue (FBBD-307, UI-170 B). */
    val also: Advice? = null,
    /** For a plan cue (UI-174 A), the corner numbers said, most time to find first. */
    val turns: List<Int> = emptyList(),
    /**
     * How long the coach expected the phrase to take at the set speech rate (FBBD-406), when it was
     * said; the log's sound start and end measure the real length against it.
     */
    val sayMicros: Long? = null,
    /** For a corner cue, the driver's name for it, said instead of [turn] ([Corner.name], FBBD-503); not logged. */
    val turnName: String? = null,
    /**
     * For a corner cue, where its [target] came from when not the corner's own (FBBD-505): its
     * theoretical best or a faster driver's lap; null for the own target.
     */
    val source: TargetSource? = null,
    /** Revision of [cornerId] at the time of this cue. Absent in older recordings. */
    val identityRevision: Int? = null,
) {
    /** What a corner cue asks for: its advice, and the second one when it has one. */
    val asked: List<Advice> get() = listOfNotNull(advice, also)

    /** The corner number the driver heard, for a corner cue. */
    val heardTurn: Int? get() = turn ?: corner
}

/**
 * The pass right after a corner cue (FBBD-28): [improved] says whether the driver moved the way the
 * cue asked; [gainMicros] is the time gained across the corner window against [Cue.before]
 * (positive is faster). [confidence] is how far [after] itself can be trusted (FBBD-177): the
 * review gives the change in numbers only when it and the cue are both High. [improved] says nothing
 * about time; [outcome] (FBBD-532) has each answer apart, null in a result made without the corner.
 */
data class CueResult(
    val tMicros: Long,
    val cue: Cue,
    val after: CornerPass,
    val improved: Boolean,
    val gainMicros: Long,
    val confidence: Confidence,
    val outcome: CueOutcome? = null,
)

/** What the track screen's cue indicator shows (FBBD-98). */
sealed interface CoachPhase {
    /** No saved track with a start/finish line, so no laps and no cues. */
    data object NoTrack : CoachPhase

    /** Laps are being learned: [done] of [needed] timed laps. */
    data class Learning(val done: Int, val needed: Int) : CoachPhase

    data object Coaching : CoachPhase

    /** Verbosity is off or lap times only. */
    data object Quiet : CoachPhase
}
