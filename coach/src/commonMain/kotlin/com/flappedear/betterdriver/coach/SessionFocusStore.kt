package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.io.CoreFiles
import com.flappedear.betterdriver.io.IOException
import com.flappedear.betterdriver.io.filesEndingWith
import com.flappedear.betterdriver.timing.geo.MaxLatitude
import com.flappedear.betterdriver.timing.geo.MaxLongitude
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * One difference between the faster and the other passes through a focus corner (FBBD-20), as
 * stored: [metric] is `brakingPoint`, `minimumSpeed` or `exitSpeed`; [other] and [faster] are the
 * medians of the two groups in [unit] (metres along the lap for a braking point). [confidence] is
 * the lowest of the passes the change uses (FBBD-177); null in records from before it was kept.
 */
@Serializable
data class FocusChangeRecord(
    val metric: String,
    val other: Double,
    val faster: Double,
    val unit: String = "",
    val measured: Boolean = true,
    val confidence: String? = null,
)

/**
 * One corner recommended for the next session (FBBD-20), as stored. [cornerId] is the corner's
 * CornerId in revision [identityRevision] of the track's corner identity (FBBD-172); both are null
 * when the analysis's corners were not the track's, and [segmentId] is then the analysis's own id.
 * [lats] and [lons] are the corner's line on the analysed session's fastest lap, so the coach can
 * place it on a track without an identity; empty where the coach does not run.
 *
 * [id] names this recommendation for good: the coaching effectiveness history (FBBD-180) records
 * against it whether it was attempted, changed the driving, improved the corner and persisted.
 */
@Serializable
data class FocusTarget(
    val id: String,
    /** `primary` or `secondary`. */
    val role: String,
    val segmentId: String,
    val cornerId: String? = null,
    val identityRevision: Int? = null,
    /** "Corner 3", as the analysis names it. */
    val name: String,
    /** What the focus area is about: `sectorGap`, `repeatedLoss`, `brakingSpread`, `minimumSpeedSpread`. */
    val kind: String,
    /** `HIGH` or `MEDIUM`; nothing weaker is ever a focus (FBBD-177). */
    val confidence: String,
    /** What a typical pass leaves against the target (the second fastest pass), seconds; null when unknown. */
    val timeAvailableSeconds: Double? = null,
    /** How far [timeAvailableSeconds] can be trusted (FBBD-177); null in records from before it was kept. */
    val timeConfidence: String? = null,
    val changes: List<FocusChangeRecord> = emptyList(),
    /** The evidence in words, as the summary showed it. */
    val observation: String = "",
    val what: String = "",
    val lats: List<Double> = emptyList(),
    val lons: List<Double> = emptyList(),
) {
    init {
        // A damaged file must fail here, where it is read, never in the coach (as [CornerPick] does).
        require(role == Primary || role == Secondary) { "unknown role: $role" }
        require(lats.size == lons.size) { "a line needs as many longitudes as latitudes" }
        require(lats.all { it.isFinite() && it in -MaxLatitude..MaxLatitude }) { "latitude out of range" }
        require(lons.all { it.isFinite() && it in -MaxLongitude..MaxLongitude }) { "longitude out of range" }
        require(timeAvailableSeconds?.isFinite() != false) { "time available not finite" }
    }

    val primary: Boolean get() = role == Primary

    /** The corner as a coach pick, null without its line. */
    fun pick(sessionId: String): CornerPick? = if (lats.isEmpty()) {
        null
    } else {
        CornerPick(name, lats, lons, sessionId, cornerId, identityRevision)
    }

    companion object {
        const val Primary = "primary"
        const val Secondary = "secondary"

        /** The id of the recommendation of [segmentId] made after session [sessionId]. */
        fun idOf(sessionId: String, segmentId: String) = "$sessionId/$segmentId"
    }
}

/**
 * What one analysed session recommended working on next at its track (FBBD-20): the primary focus
 * first, then at most two secondary ones; none when nothing was clear enough. Kept per track and
 * session, so the history of recommendations stays (FBBD-180 adds what came of each).
 */
@Serializable
data class SessionFocusRecord(
    val format: String = Format,
    val version: Int = Version,
    val trackId: String,
    val sessionId: String,
    /** When the session started; the latest session's focus is the next session's. */
    val sessionStartUtcMillis: Long,
    val algorithm: String = "",
    val targets: List<FocusTarget> = emptyList(),
    /** The exercises proposed after the session (FBBD-418), at most [MaxExercises]; none in older records. */
    val exercises: List<ExerciseProposal> = emptyList(),
    /** The driver's pick among [exercises], or skip; null until answered. */
    val exercisePick: ExercisePick? = null,
    /** What came of the picked exercise in the next session it was worked on (FBBD-419). */
    val exerciseOutcome: ExerciseOutcome? = null,
    val trackRevision: Int? = null,
    val trackLayout: String? = null,
    /** Reanalysis keeps the answer in history, even when its corner no longer applies. */
    val historicalExercise: Boolean = false,
) {
    /** The targets as coach picks, the primary first. */
    fun picks(): List<CornerPick> = targets.sortedBy { !it.primary }.mapNotNull { it.pick(sessionId) }

    /** The exercise picked (FBBD-418); null when none was picked, or the pick was to skip. */
    val exercise: ExerciseProposal? get() = exercisePick?.id?.let { id -> exercises.firstOrNull { it.id == id } }

    companion object {
        const val Format = "betterdriver-session-focus"
        const val Version = 1
    }
}

/**
 * The next-session focus of each analysed session (FBBD-20), one `<track id>/<session id>.json` in
 * [dir]. The app writes it when a session's analysis is made; the coach reads the track's latest at
 * each session start ([latest]), so the next session works on it first. Writes are synced and
 * renamed into place; a file that cannot be read counts as none. Shared by the Android app and the
 * iOS app (FBBD-359).
 */
@Suppress("TooManyFunctions") // Read, keep and delete; the exercise pick (FBBD-418).
class SessionFocusStore(private val dir: String) {
    // Defaults written too, so every file says its format and version and a newer one is never misread.
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun get(trackId: String, sessionId: String): SessionFocusRecord? =
        read(fileFor(trackId, sessionId))?.takeIf { it.trackId == trackId && it.sessionId == sessionId }

    /** Every session's record at [trackId], oldest first. */
    fun history(trackId: String): List<SessionFocusRecord> =
        CoreFiles.join(dir, checkedTrackId(trackId)).let { d ->
            CoreFiles.filesEndingWith(d, Suffix).mapNotNull { name ->
                read(CoreFiles.join(d, name))?.takeIf { it.trackId == trackId && name == it.sessionId + Suffix }
            }
        }.sortedWith(compareBy({ it.sessionStartUtcMillis }, { it.sessionId }))

    /**
     * The focus the next session at [trackId] works on: that of the latest session with one, not
     * [exclude] (the session being driven). A later session with nothing clear enough to work on
     * leaves the earlier focus standing: it does not show the earlier one was dealt with. A record
     * whose session is gone ([kept] false) is never used, even if deleting it failed.
     */
    fun latest(trackId: String, exclude: String? = null, kept: (String) -> Boolean = { true }): SessionFocusRecord? =
        history(trackId).lastOrNull { r -> r.sessionId != exclude && r.targets.isNotEmpty() && kept(r.sessionId) }

    /**
     * The record whose exercise the next session at [trackId] works on (FBBD-418): that of the latest
     * session with proposals, not [exclude] and still [kept], when an exercise was picked there. A
     * skip, or proposals not answered, leave no exercise: an older pick is not brought back.
     */
    fun latestExercise(
        trackId: String,
        exclude: String? = null,
        kept: (String) -> Boolean = { true },
    ): SessionFocusRecord? =
        history(trackId).lastOrNull { r -> r.sessionId != exclude && r.exercises.isNotEmpty() && kept(r.sessionId) }
            ?.takeIf { it.exercise != null }

    /**
     * Keeps the driver's answer to session [sessionId]'s proposals at [trackId] (FBBD-418): exercise
     * [id], or a skip when null, at [atUtcMillis]. Returns the record as saved; null when there is no
     * record. Throws [IllegalArgumentException] for an id that is not one of its proposals.
     */
    fun pickExercise(trackId: String, sessionId: String, id: String?, atUtcMillis: Long): SessionFocusRecord? {
        val r = get(trackId, sessionId) ?: return null
        require(id == null || r.exercises.any { it.id == id }) { "no exercise $id in $sessionId" }
        val picked = r.copy(exercisePick = ExercisePick(id, atUtcMillis))
        write(picked)
        return picked
    }

    /**
     * Keeps what came of session [sessionId]'s picked exercise at [trackId] (FBBD-419): [outcome],
     * replacing an earlier one. The same driven session's answer is kept, as long as the question is
     * still asked. Returns the record as saved; null when there is no record.
     */
    fun recordOutcome(trackId: String, sessionId: String, outcome: ExerciseOutcome): SessionFocusRecord? {
        val r = get(trackId, sessionId) ?: return null
        val old = r.exerciseOutcome?.takeIf { it.drivenSessionId == outcome.drivenSessionId && outcome.asked }
        val kept = r.copy(exerciseOutcome = outcome.copy(answer = old?.answer))
        if (kept != r) write(kept)
        return kept
    }

    /**
     * Keeps the answer to the question after session [sessionId]'s exercise result at [trackId]
     * (FBBD-419): one of [ExerciseAnswers], or null to clear it. Returns the record as saved; null
     * when there is no record or no question was asked.
     */
    fun answerQuestion(trackId: String, sessionId: String, answer: String?): SessionFocusRecord? {
        val r = get(trackId, sessionId)
        val outcome = r?.exerciseOutcome?.takeIf { it.asked } ?: return null
        return r.copy(exerciseOutcome = outcome.copy(answer = answer)).also(::write)
    }

    /**
     * Keeps session [sessionId]'s proposals at [trackId] as [exercises] while none was picked or skipped
     * (FBBD-419: an answer given since drops an explained gap). Returns the record as it now is; null
     * when there is no record.
     */
    fun replaceProposals(trackId: String, sessionId: String, exercises: List<ExerciseProposal>): SessionFocusRecord? {
        val r = get(trackId, sessionId) ?: return null
        val open = r.exercisePick == null && r.exercises != exercises
        return if (open) r.copy(exercises = exercises).also(::write) else r
    }

    private fun write(r: SessionFocusRecord) =
        writeAtomically(fileFor(r.trackId, r.sessionId), json.encodeToString(SessionFocusRecord.serializer(), r))

    /** Deletes session [sessionId]'s record at every track, with the session; returns whether none is left. */
    fun deleteSession(sessionId: String): Boolean {
        val name = checkedSessionId(sessionId) + Suffix
        val files = trackDirs().map { CoreFiles.join(it, name) }
        files.forEach(CoreFiles::delete)
        return files.none(CoreFiles::exists)
    }

    /**
     * Saves [record] unless the same is saved already; returns whether it wrote. Throws [IOException]
     * when the session's record at another track could not be deleted: the save failed, as that
     * track's coach could still hand out the old focus. The next save tries the delete again.
     */
    fun save(record: SessionFocusRecord): Boolean {
        val f = fileFor(record.trackId, record.sessionId)
        // Analysed again, a session keeps the exercise answered and its proposals as they were then (FBBD-418).
        val old = read(f)?.takeIf { it.exercisePick != null && record.exercisePick == null }
        @Suppress("NAME_SHADOWING")
        val record = old?.let {
            record.copy(
                exercises = it.exercises, exercisePick = it.exercisePick, exerciseOutcome = it.exerciseOutcome,
                historicalExercise = it.historicalExercise || it.trackRevision != record.trackRevision ||
                    it.trackLayout != record.trackLayout,
            )
        } ?: record
        // One record per session: analysed again at another track, it leaves the old track (FBBD-20).
        val name = checkedSessionId(record.sessionId) + Suffix
        val elsewhere = trackDirs().filter { it != CoreFiles.join(dir, record.trackId) }
            .map { CoreFiles.join(it, name) }.filter(CoreFiles::exists)
        elsewhere.forEach(CoreFiles::delete)
        val wrote = if (read(f) == record) {
            elsewhere.isNotEmpty()
        } else {
            writeAtomically(f, json.encodeToString(SessionFocusRecord.serializer(), record))
            true
        }
        val left = elsewhere.filter(CoreFiles::exists)
        if (left.isNotEmpty()) throw IOException("old focus records not deleted: ${left.joinToString()}")
        return wrote
    }

    /** Deletes every record of [trackId], with its track (FBBD-157); returns whether none is left. */
    fun delete(trackId: String): Boolean {
        return CoreFiles.deleteRecursively(CoreFiles.join(dir, checkedTrackId(trackId)))
    }

    /** The folders of the tracks with records. */
    private fun trackDirs(): List<String> =
        CoreFiles.list(dir).map { CoreFiles.join(dir, it) }.filter(CoreFiles::isDirectory)

    private fun read(f: String): SessionFocusRecord? {
        if (!CoreFiles.isFile(f)) return null
        return try {
            json.decodeFromString(SessionFocusRecord.serializer(), CoreFiles.readText(f))
                .takeIf { it.format == SessionFocusRecord.Format && it.version == SessionFocusRecord.Version }
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun fileFor(trackId: String, sessionId: String) =
        CoreFiles.join(CoreFiles.join(dir, checkedTrackId(trackId)), checkedSessionId(sessionId) + Suffix)

    private companion object {
        const val Suffix = ".json"
    }
}

/** [sessionId], once it is known to be safe as a file name. */
internal fun checkedSessionId(sessionId: String): String {
    require(sessionId.isNotBlank() && sessionId.all { it.isLetterOrDigit() || it in "-_." } && sessionId != "." &&
        sessionId != "..") { "bad session id: $sessionId" }
    return sessionId
}
