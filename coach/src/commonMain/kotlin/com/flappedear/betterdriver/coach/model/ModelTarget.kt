package com.flappedear.betterdriver.coach.model

import kotlinx.serialization.Serializable

/**
 * What a model target was worked out from (FBBD-514): the venue map's geometry, the layout driven,
 * the conditions and the car model. A target is only good while all four are what they were.
 */
@Serializable
data class ModelVersions(val geometry: String, val layout: String, val conditions: String, val car: String)

/** Where a change is, by the bends of its complex, and which way it moves the car. */
@Serializable
data class ModelWords(
    val place: ModelPlace,
    /** The bend the place is told by turns left; false right. */
    val bendLeft: Boolean,
    /** The car is to move left; false right. */
    val moveLeft: Boolean,
    /** The move is towards the middle of the road from where he drives now. */
    val towardsMiddle: Boolean,
) {
    /** Plain English for logs and tests; what is spoken is the phrase book's (FBBD-516). */
    val english: String
        get() {
            val bend = if (bendLeft) "left" else "right"
            val where = when (place) {
                ModelPlace.Before -> "Before the $bend"
                ModelPlace.In -> "In the $bend"
                ModelPlace.After -> "After the $bend"
            }
            val side = if (moveLeft) "left" else "right"
            return if (towardsMiddle) "$where, stay closer to the middle" else "$where, stay further $side"
        }
}

@Serializable
enum class ModelPlace { Before, In, After }

/**
 * One change asked of the driver, worked out by the model and not copied from a lap of his
 * (FBBD-514): a target of its own origin, never mixed with the targets taken from his own passes.
 * The line moves [meters] (positive left) at [lapMeters] round the lap, fading out
 * [halfMeters] either side. [predictedSeconds] is what it can be counted on for after the model's
 * error, [fullSeconds] what the model gives it done in full; what a later pass measures is kept
 * apart, in [ModelResult].
 */
@Serializable
data class ModelTask(
    val id: Int,
    val complex: Int,
    /** The change's middle as a station of the complex's own stretch, and its half width in stations. */
    val station: Int,
    val halfStations: Int,
    val meters: Double,
    val lapMeters: Double,
    val halfMeters: Double,
    val predictedSeconds: Double,
    val fullSeconds: Double,
    /** The model's usual error and one pass's spread when this was worked out. */
    val errorBiasSeconds: Double,
    val errorSpreadSeconds: Double,
    /** His typical time over the complex, entry speed and place across the road before the change. */
    val baseSeconds: Double,
    val entryMps: Double,
    val baseOffsetMeters: Double,
    val versions: ModelVersions,
    /** The lap after which it was given. */
    val lap: Int,
    val words: ModelWords,
) {
    /** Two tasks asking the same thing, whenever worked out. */
    val key: String get() = "$complex:$station:${if (meters > 0) "L" else "R"}"
}

/** What became of a task on one pass (FBBD-514). */
@Serializable
enum class ModelOutcome {
    /** He made the change and the pass was faster by more than passes differ anyway. */
    DoneFaster,

    /** He made the change; no gain can be told from one pass. */
    DoneNoGain,

    /** He drove his old line. */
    NotDone,

    /** The pass says nothing: no clean pass, another entry speed, or he was not asked. */
    Inconclusive,
}

/**
 * One pass judged against a task. [predictedSeconds] is the model's word, [measuredSeconds] the
 * clock's: his typical time before less this pass; null when the pass could not be timed.
 */
@Serializable
data class ModelResult(
    val taskId: Int,
    val lap: Int,
    val outcome: ModelOutcome,
    val movedMeters: Double?,
    val predictedSeconds: Double,
    val measuredSeconds: Double?,
    val reason: String,
    /** Whether he was told: false in observation mode and on a lap the cue was held back. */
    val heard: Boolean,
)
