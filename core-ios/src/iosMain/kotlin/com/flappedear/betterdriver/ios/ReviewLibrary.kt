@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.flappedear.betterdriver.ios

import com.flappedear.betterdriver.analysis.coaching.CoachingHistoryStore
import com.flappedear.betterdriver.analysis.laps.deriveSourceLapSession
import com.flappedear.betterdriver.analysis.line.DayPlanStore
import com.flappedear.betterdriver.analysis.line.LinePlan
import com.flappedear.betterdriver.analysis.line.LinePlanStore
import com.flappedear.betterdriver.analysis.line.LineSession
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.analysis.review.LapVideoReview
import com.flappedear.betterdriver.analysis.review.PickerSession
import com.flappedear.betterdriver.analysis.review.PickerTrack
import com.flappedear.betterdriver.analysis.review.ReviewedSession
import com.flappedear.betterdriver.analysis.review.TrackProposal
import com.flappedear.betterdriver.analysis.review.indexedClips
import com.flappedear.betterdriver.analysis.review.pickerSession
import com.flappedear.betterdriver.analysis.review.pickerTracks
import com.flappedear.betterdriver.analysis.review.recordedTrack
import com.flappedear.betterdriver.analysis.review.reviewSession
import com.flappedear.betterdriver.analysis.review.savedTrackId
import com.flappedear.betterdriver.analysis.review.sessionVideoSource
import com.flappedear.betterdriver.analysis.review.trackFor
import com.flappedear.betterdriver.analysis.review.trackProposal as proposeFromSession
import com.flappedear.betterdriver.analysis.summary.SessionProgress
import com.flappedear.betterdriver.analysis.weather.WeatherUi
import com.flappedear.betterdriver.coach.CoachPicksStore
import com.flappedear.betterdriver.coach.DrivePinned
import com.flappedear.betterdriver.coach.PinnedSession
import com.flappedear.betterdriver.coach.driveFocus
import com.flappedear.betterdriver.coach.lastTimeHere
import com.flappedear.betterdriver.coach.CueCountsText
import com.flappedear.betterdriver.coach.CueReview
import com.flappedear.betterdriver.coach.SessionFocusStore
import com.flappedear.betterdriver.coach.card
import com.flappedear.betterdriver.coach.coachCandidates
import com.flappedear.betterdriver.coach.coaches
import com.flappedear.betterdriver.coach.focusRecord
import com.flappedear.betterdriver.coach.CoachEvents
import com.flappedear.betterdriver.coach.resultLine
import com.flappedear.betterdriver.coach.keepExerciseOutcome
import com.flappedear.betterdriver.coach.answerExercise as keepAnswer
import com.flappedear.betterdriver.coach.exerciseCards as sharedExerciseCards
import com.flappedear.betterdriver.coach.notSaid
import com.flappedear.betterdriver.coach.rememberCueCounts
import com.flappedear.betterdriver.feature.analysis.CoachingCardUi
import com.flappedear.betterdriver.feature.analysis.ExerciseCardsUi
import com.flappedear.betterdriver.feature.analysis.ExercisePickUi
import com.flappedear.betterdriver.feature.analysis.ExerciseResultUi
import com.flappedear.betterdriver.feature.analysis.CornerLapsUi
import com.flappedear.betterdriver.feature.analysis.QualityUi
import com.flappedear.betterdriver.feature.analysis.TrackDayState
import com.flappedear.betterdriver.format.fixed
import com.flappedear.betterdriver.io.CoreFiles
import com.flappedear.betterdriver.recorder.log.CoreLog
import com.flappedear.betterdriver.recorder.log.logInfo
import com.flappedear.betterdriver.recorder.log.logLine
import com.flappedear.betterdriver.recorder.store.DeleteResult
import com.flappedear.betterdriver.recorder.store.SessionState
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.recorder.store.StoredSession
import com.flappedear.betterdriver.recorder.video.VideoFiles
import com.flappedear.betterdriver.timing.circuits.CircuitList
import com.flappedear.betterdriver.timing.circuits.CircuitListException
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackJson
import com.flappedear.betterdriver.timing.track.TrackRevision
import com.flappedear.betterdriver.transfer.ReceivedBundle
import com.flappedear.betterdriver.transfer.SessionInbox
import com.flappedear.betterdriver.transfer.SessionOutbox
import com.flappedear.betterdriver.transfer.foreign.ForeignInbox
import com.flappedear.betterdriver.transfer.foreign.ImportedSession
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSFileManager
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone
import platform.Foundation.NSLock
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * The app's sessions and tracks for the iPad review (FBBD-331), under [base] (the app's Application
 * Support folder): sessions in base/sessions, as the recorder writes them, tracks in base/tracks,
 * imports staged in base/transfer. Everything Swift calls that can fail is marked @Throws, so a bad
 * file becomes a Swift error instead of ending the app.
 */
@Suppress("TooManyFunctions") // The app's one Kotlin entry for the review: list, read, import.
class ReviewLibrary(base: String) {
    val sessionsRoot = "$base/sessions"
    private val tracksRoot = "$base/tracks"
    private val store = SessionStore(sessionsRoot)
    private val inbox = SessionInbox(sessionsRoot, "$base/transfer", tracksRoot)
    private val plans = LinePlanStore(linePlansDir(base))
    private val days = DayPlanStore(dayPlansDir(base))
    private val focus = SessionFocusStore(sessionFocusDir(base))
    private val trackFiles = TrackLibrary(tracksRoot, sessionsRoot)
    private val foreign = ForeignInbox(sessionsRoot, "$base/transfer")
    private val cueCountsFile = "$base/coach/cues.txt"
    private val cueCountLock = NSLock()
    private val coachPicks = CoachPicksStore(coachPicksDir(base))
    private val coachPickLock = NSLock()
    private val quality = SessionQualityReports(sessionsRoot, tracksRoot)

    /**
     * The Data quality card of session [id] (FBBD-183, FBBD-365): its checks passed, failed and not
     * measured, with each failure, from the report kept beside it as on Android; null when there is none.
     */
    fun quality(id: String): QualityUi? = quality.card(id)

    /** Every check of session [id] as `id=VERDICT value`, for the UI tests' gates (FBBD-376); null with no report. */
    fun qualityChecks(id: String): String? = quality.checks(id)

    private val weather = SessionWeatherCards(sessionsRoot)

    /**
     * The Weather card of session [id] (FBBD-403), as Android's: kept by the recording, or fetched now
     * when it is missing; null when there is none. Blocking: not on the main thread.
     */
    fun weather(id: String): WeatherUi? = weather.card(id)

    /** The coaching history (FBBD-180), kept as Android keeps it: one record per analysed session. */
    private val history = CoachingHistoryStore(coachingHistoryDir(base))

    /** The progression at each track (FBBD-181), read from and kept in the coaching history. */
    val progressions = TrackProgressions(store, trackFiles, history)

    /** Every session with readable metadata, newest first; one still recording is left out. */
    fun sessions(): List<StoredSession> = store.list().filter { it.state != SessionState.RECORDING }

    /** Deletes session [id] with everything in its folder, its video included, as Android (FBBD-90). */
    fun delete(id: String): DeleteResult = store.delete(id).also { r ->
        if (r == DeleteResult.DELETED || r == DeleteResult.NOT_FOUND) forgetFocus(id)
    }

    /** Deletes session [id]'s next-session focus with it, as Android does, so the coach never works from it. */
    @Suppress("TooGenericExceptionCaught") // A focus left behind is logged; the session is gone either way.
    private fun forgetFocus(id: String) {
        try {
            if (!focus.deleteSession(id)) logLine(CoreLog.LevelWarn, FocusTag, "session focus of $id not deleted")
        } catch (e: Exception) {
            logLine(CoreLog.LevelWarn, FocusTag, "session focus of $id not deleted", e)
        }
    }

    /**
     * Writes session [id] as a .bdsession under [outRoot] to share, as Android's Share: its files,
     * video included, and the saved track it was timed with, so it opens with its laps on Android
     * or another iPhone. Returns the file's path; [onProgress] gets bytes written and their total.
     */
    @Throws(Exception::class)
    fun share(id: String, outRoot: String, onProgress: (written: Long, total: Long) -> Unit): String =
        SessionOutbox(sessionsRoot, outRoot).write(id, timedTrack(id), onProgress)

    /**
     * The saved track session [id] is timed with, as its review finds it: the one it recorded at
     * start (Android's share sends that one), else the saved track it was driven at. None if unreadable.
     * The recorded one is found from the session's events alone, as Android's Transfers.trackOf: its
     * samples are read only for a session that recorded none (FBBD-393), as a long session's samples
     * take tens to hundreds of MB, on top of the copy of its video that follows.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun timedTrack(id: String): Track? = try {
        val saved = tracks()
        recordedTrack(store.read(id, samples = false), saved) ?: trackFor(store.read(id), saved)
    } catch (_: Exception) {
        null
    }

    /**
     * Laps, best, theoretical best and where to find time of session [id], as Android works them
     * out: the targets come from the other sessions at its track (LineSessions on Android). The
     * result keeps the analysis, so Compare can pick another lap without reading the session again.
     * The session's line plan is kept for the track's next coached session, as Android keeps it
     * (FBBD-333); a plan that cannot be saved only leaves the coach without one. The track's corner
     * identity the analysis makes is stored, as Android's analysis stores it (FBBD-172).
     */
    @Throws(Exception::class)
    fun review(id: String): ReviewedSession {
        val saved = tracks()
        val keep = { trackId: String, expected: TrackRevision?, made: TrackRevision ->
            trackFiles.updateIdentity(trackId, expected, made)?.identity
        }
        val reviewed = reviewSession(store.read(id), saved, keep) { track -> lineSessions(id, track, saved) }
        reviewed.linePlan?.let(::savePlan)
        keepFocus(reviewed, id)
        return reviewed
    }

    /**
     * Keeps what session [id] recommends working on next (FBBD-20, FBBD-424), as Android's analysis
     * keeps it: the next coached session at its track works on it first, and the Drive tab's Next
     * session here shows it. Written only when it changed; one that cannot be saved is logged.
     */
    @Suppress("TooGenericExceptionCaught") // A focus that cannot be kept only leaves the coach without it.
    private fun keepFocus(reviewed: ReviewedSession, id: String) {
        val track = reviewed.review.track
        val plan = reviewed.focusPlan
        val start = reviewed.startUtcMillis
        if (track == null || plan == null || start == null) return
        val corners = if (coaches(track)) coachCandidates(reviewed.flaggableCorners, id) else emptyMap()
        val learning = reviewed.learning
        try {
            // A gap explained after an earlier exercise at the track is not proposed again (FBBD-419).
            val record = focusRecord(track.id, id, start, plan, corners, learning, focus.history(track.id))
                .copy(trackRevision = track.revision, trackLayout = track.layout)
            if (focus.save(record)) {
                logInfo("SessionFocus", "session focus of $id: ${record.targets.joinToString { it.name }}")
            }
            // What came of the exercise worked on in this session, kept with the session it was picked after.
            val worked = CoachEvents.exerciseWorked(reviewed.events)
            learning?.let { keepExerciseOutcome(focus, track.id, id, worked, it) }
                ?.let { logInfo("SessionFocus", it.resultLine()) }
        } catch (e: Exception) {
            logLine(CoreLog.LevelWarn, FocusTag, "session focus of $id not saved", e)
        }
    }

    // A plan that cannot be saved only leaves the next coached session without it.
    @Suppress("TooGenericExceptionCaught")
    private fun savePlan(plan: LinePlan) {
        try {
            plans.save(plan)
        } catch (_: Exception) {
        }
    }

    /**
     * The summary's coaching history card of [reviewed] (session [id]), as Android's (FBBD-180,
     * FBBD-310, FBBD-364): its record is kept in the coaching history, then what came of the focus it
     * worked on and whether earlier gains held are worded by the shared core. Call after [review],
     * which keeps the session's line plan. Empty when there is nothing to show or it cannot be read.
     * Off the main thread.
     */
    // A history that cannot be read or kept only leaves the card out.
    @Suppress("TooGenericExceptionCaught")
    fun coaching(reviewed: ReviewedSession, id: String): CoachingCardUi = try {
        sessionCoachingCard(reviewed, id, history, plans) { trackFiles.get(it) != null }
    } catch (_: Exception) {
        CoachingCardUi.None
    }

    /**
     * The learning coach's cards on session [id]'s Summary (FBBD-418, FBBD-419), as Android's: what came
     * of its exercise and the pick for the next session, worded by the shared core. Call after
     * [review], which keeps the session's record. Null with none, or when they cannot be read. Off the
     * main thread.
     */
    // Records that cannot be read only leave the cards out.
    @Suppress("TooGenericExceptionCaught")
    fun exerciseCards(reviewed: ReviewedSession, id: String): ExerciseCardsUi? = try {
        reviewed.review.track?.let { sharedExerciseCards(it.id, focus.history(it.id), id) }
    } catch (_: Exception) {
        null
    }

    /**
     * Keeps exercise [exerciseId] picked on [pick]'s card for the next session, or a skip when null
     * (UI-323 B), as Android; returns session [id]'s cards as they now read. Off the main thread.
     */
    @Suppress("TooGenericExceptionCaught") // A pick that cannot be saved leaves the card as it was.
    fun pickExercise(pick: ExercisePickUi, exerciseId: String?, id: String): ExerciseCardsUi? {
        try {
            focus.pickExercise(pick.trackId, pick.sessionId, exerciseId, nowUtcMillis())
            logInfo(FocusTag, "exercise.pick session=${pick.sessionId} exercise=${exerciseId ?: "skip"}")
        } catch (e: Exception) {
            logLine(CoreLog.LevelWarn, FocusTag, "exercise pick of ${pick.sessionId} not saved", e)
        }
        return cardsAt(pick.trackId, id)
    }

    /**
     * Keeps [answer] to [result]'s optional question, or none when null (UI-326 A), as Android; returns
     * session [id]'s cards as they now read. Off the main thread.
     */
    @Suppress("TooGenericExceptionCaught") // An answer that cannot be saved leaves the card as it was.
    fun answerExercise(result: ExerciseResultUi, answer: String?, id: String): ExerciseCardsUi? {
        try {
            keepAnswer(focus, result.trackId, result.sourceSessionId, id, answer)
            logInfo(FocusTag, "exercise.answer session=${result.sourceSessionId} answer=${answer ?: "-"}")
        } catch (e: Exception) {
            logLine(CoreLog.LevelWarn, FocusTag, "exercise answer of ${result.sourceSessionId} not saved", e)
        }
        return cardsAt(result.trackId, id)
    }

    @Suppress("TooGenericExceptionCaught") // Records that cannot be read only leave the cards out.
    private fun cardsAt(trackId: String, id: String): ExerciseCardsUi? = try {
        sharedExerciseCards(trackId, focus.history(trackId), id)
    } catch (_: Exception) {
        null
    }

    /**
     * The track to make from session [id] when it was driven at no saved track with a line
     * (FBBD-367, Android's FBBD-151 offer); null otherwise, or when it cannot be read.
     */
    @Suppress("TooGenericExceptionCaught") // An unreadable session has nothing to offer.
    fun trackProposal(id: String): TrackProposal? = try {
        val data = store.read(id)
        proposeFromSession(data, tracks(), circuits, sessionLabel(data.info.startUtcMillis))
    } catch (_: Exception) {
        null
    }

    /** The track editor on [proposal]'s track, with its session's drive to place lines on. */
    fun proposalEditor(proposal: TrackProposal): TrackEditor = TrackEditor(
        proposal.track,
        listOf(EditorSession(proposal.label, proposal.fixes)),
        stored = trackFiles.get(proposal.track.id),
    )

    /**
     * Every other session at [track], newest first, read one at a time as the line analysis asks,
     * at most [MaxLineSessions] of the [MaxScannedSessions] newest. One that names another saved
     * track is skipped without reading its samples; one that cannot be read is left out.
     */
    // A session that cannot be read is left out, whatever the reason.
    @Suppress("TooGenericExceptionCaught")
    private fun lineSessions(id: String, track: Track, saved: List<Track>): Sequence<LineSession> {
        val listed = sessions()
        val profile = listed.firstOrNull { it.id == id }?.info ?: return emptySequence()
        return listed.asSequence()
            .filter { it.id != id && profile.sharesReferenceWith(it.info) }
            .take(MaxScannedSessions)
            .mapNotNull { s ->
                try {
                    val named = savedTrackId(store.read(s.id, samples = false).events)
                    if (named != null && named != track.id) return@mapNotNull null
                    val data = store.read(s.id)
                    if (trackFor(data, saved)?.id != track.id) return@mapNotNull null
                    val session = telemetrySessionOf(data, track)
                    LineSession(session, deriveSourceLapSession(session), sessionLabel(s.info.startUtcMillis), s.id)
                } catch (_: Exception) {
                    null
                }
            }
            .take(MaxLineSessions)
    }

    /**
     * Session [id], reviewed as [reviewed], against the earlier sessions at its track, as Android's
     * summary card shows it (FBBD-122, FBBD-175); null when it is at no track or cannot be read.
     * Reads up to 60 sessions, so never on the main thread.
     */
    @Suppress("TooGenericExceptionCaught") // Swift cannot catch a Kotlin exception; it must not cross.
    fun progress(reviewed: ReviewedSession, id: String): SessionProgress? = try {
        val start = store.read(id, samples = false).info.startUtcMillis
        sessionProgress(store, reviewed, id, start, tracks(), ::sessionLabel)
    } catch (_: Exception) {
        null
    }

    /**
     * The track day of sessions [ids] (FBBD-315), as Android's track day page reads it; kept as the
     * track's day plan, so the next day there starts on its focus and measures it.
     */
    fun trackDay(ids: List<String>): TrackDayState = trackDayState(store, tracks(), days, trackFiles, ids)

    /**
     * The fastest lap of [reviewed] (session [id]) against timed lap [otherIndex] on video, as
     * Android's lap review; null when the review does not have both laps. Without video the laps
     * still compare.
     */
    fun videoReview(reviewed: ReviewedSession, id: String, otherIndex: Int): LapVideoReview? {
        val dir = videoDir(id)
        return reviewed.videoReview(otherIndex, clipIndex(dir), dir, ::fileExists)
    }

    /**
     * The corners of [reviewed] (session [id]) that carry Where time goes' coach flag and those flagged
     * at its track (FBBD-363, Android's FBBD-148); none when the picks cannot be read. Off the main thread.
     */
    // Unreadable picks only leave the flags off.
    @Suppress("TooGenericExceptionCaught")
    fun coachFlags(reviewed: ReviewedSession, id: String): CoachFlags = try {
        SessionCoachFlags(coachPicks, reviewed, id).flags()
    } catch (_: Exception) {
        CoachFlags.None
    }

    /**
     * Flags or unflags corner [cornerId] of [reviewed] (session [id]) for the spoken coach's next
     * session at its track, as Android's flag; the flags as stored after. Off the main thread.
     */
    // A pick that cannot be stored leaves the flags as they were.
    @Suppress("TooGenericExceptionCaught")
    fun toggleCoachFlag(reviewed: ReviewedSession, id: String, cornerId: String): CoachFlags {
        coachPickLock.lock()
        try {
            return SessionCoachFlags(coachPicks, reviewed, id).toggle(cornerId)
        } catch (_: Exception) {
            return coachFlags(reviewed, id)
        } finally {
            coachPickLock.unlock()
        }
    }

    /**
     * Every counted pass through corner [cornerId] of [reviewed] (session [id]) with its traces and
     * its clip of the session's video, as Android's Corner laps screen (FBBD-93, FBBD-153); null
     * without a counted lap. Off the main thread.
     */
    fun everyPass(reviewed: ReviewedSession, id: String, cornerId: String): CornerLapsUi? {
        val dir = videoDir(id)
        return reviewed.everyPass(cornerId, clipIndex(dir), dir, ::fileExists)
    }

    /**
     * Timed laps [aIndex] against [bIndex] of [reviewed] (session [id]) on video, as Android opens two
     * passes of a corner in the lap review; null when the review does not have both laps.
     */
    fun lapsOnVideo(reviewed: ReviewedSession, id: String, aIndex: Int, bIndex: Int): LapVideoReview? {
        val dir = videoDir(id)
        return reviewed.lapsOnVideo(aIndex, bIndex, clipIndex(dir), dir, ::fileExists)
    }

    /**
     * The laps of the newest sessions at each saved track for Compare laps (FBBD-92), as Android's
     * lap picker reads them: each session is replayed into laps at the track it was driven at, with
     * its video, and kept until it or the saved tracks change. Off the main thread.
     */
    // A damaged session is left out; the others still load.
    @Suppress("TooGenericExceptionCaught")
    fun lapPicker(): List<PickerTrack> {
        pickerLock.lock()
        try {
            val saved = tracks().filter { it.timeable }
            val revisions = saved.associate { it.id to it.revision }
            val newest = sessions().take(MaxPickerSessions)
            pickerCache.keys.retainAll(newest.map { it.id }.toSet())
            val read = newest.mapNotNull { s ->
                val dir = videoDir(s.id)
                val stamp = PickerStamp(
                    s.durationMicros, revisions, pickerFiles(store.dir(s.id)), pickerFiles(dir),
                    readSmall("$dir/$ClipIndexFile"),
                )
                val known = pickerCache[s.id]?.takeIf { it.first == stamp }
                val entry = known?.second ?: try {
                    val data = store.read(s.id)
                    trackFor(data, saved)?.let { track ->
                        val clips = stamp.index?.let(::indexedClips).orEmpty()
                        val video = sessionVideoSource(data, clips, dir, ::fileExists)
                        pickerSession(data, track, sessionLabel(s.info.startUtcMillis), video)?.let { track.id to it }
                    }
                } catch (_: Exception) {
                    null
                }
                pickerCache[s.id] = stamp to entry
                entry
            }
            return pickerTracks(read, saved)
        } finally {
            pickerLock.unlock()
        }
    }

    // A whole video file to play, as the Video tab and the export check (FBBD-426); remembered until
    // the session's video files change, as every reload asks.
    private val videoPresence = VideoPresence(store)
    private val rows = SessionRows(store, ::tracks, videoPresence::has)

    /** Each listed session's row, as Android's (UI-139 C): its detail line and best lap. Off the main thread. */
    fun sessionRows(): Map<String, SessionRowFacts> = rows.read(sessions())

    /**
     * Drive's Pinned cards (UI-308 A, FBBD-421) at the saved track [trackId] the phone is at, named
     * [track] on screen: the focus the last session there kept for the next one (FBBD-20) and the last
     * day there, worked out by the shared core as on Android. Nothing while the track is unknown or
     * when it cannot be read. Reads the sessions' laps: off the main thread.
     */
    @Suppress("TooGenericExceptionCaught") // Swift cannot catch a Kotlin exception; the cards are only left out.
    fun drivePinned(trackId: String?, track: String?): DrivePinned = try {
        val listed = sessions()
        val ids = listed.map { it.id }.toSet()
        val next = trackId?.let { driveFocus(focus.latest(it, kept = { id -> id in ids })) }
        val zone = NSTimeZone.localTimeZone
        val pinned = listed.map { s ->
            val start = s.info.startUtcMillis
            val at = NSDate.dateWithTimeIntervalSince1970(start / MillisPerSecond)
            val offset = zone.secondsFromGMTForDate(at) * MillisPerSecondLong
            PinnedSession(s.id, s.info.track, start, (start + offset).floorDiv(MillisPerDay), recording = false)
        }
        DrivePinned(next, lastTimeHere(pinned, rows.facts(listed), track))
    } catch (_: Exception) {
        DrivePinned()
    }

    private val pickerLock = NSLock()
    private val pickerCache = HashMap<String, Pair<PickerStamp, Pair<String, PickerSession>?>>()

    /** Compare the index itself too. A new alignment can have exactly the old size and timestamp. */
    private data class PickerStamp(
        val durationMicros: Long?,
        val tracks: Map<String, Int>,
        val session: Map<String, PickerFile>,
        val video: Map<String, PickerFile>,
        val index: String?,
    )

    private fun videoDir(id: String) = "${store.dir(id)}/${VideoFiles.DIR}"

    private fun clipIndex(dir: String) = readSmall("$dir/$ClipIndexFile")?.let(::indexedClips).orEmpty()

    /** [value] with two decimals, as Android's screens write seconds. */
    fun twoDecimals(value: Double): String = fixed(value, 2)

    /** The saved tracks, as the track list reads them; a file that does not read as a track is set aside. */
    fun tracks(): List<Track> = trackFiles.list()

    /** Unpacks and checks the .bdsession at [path]; see SessionInbox.receive. */
    @Throws(Exception::class)
    fun receive(path: String, onProgress: (read: Long, total: Long) -> Unit): ReceivedBundle =
        inbox.receive(path, onProgress)

    /** A session with the received one's id is already here. */
    fun exists(received: ReceivedBundle): Boolean = inbox.exists(received)

    /** The bundle's track differs from the saved track of its id: ask before replacing it. */
    fun trackDiffers(received: ReceivedBundle): Boolean = inbox.trackDiffers(received)

    /**
     * Adds the received session; with one of its id here, [replace] picks which stays, and
     * [replaceTrack] whether the bundle's track replaces a saved one of its id.
     */
    @Throws(Exception::class)
    fun accept(received: ReceivedBundle, replace: Boolean, replaceTrack: Boolean): ImportOutcome {
        if (!inbox.accept(received, replace, replaceTrack)) return ImportOutcome.KEPT
        // A replacement may preserve all file attributes. Evict after publication, outside the inbox lock.
        pickerLock.lock()
        try {
            if (replaceTrack) pickerCache.clear() else pickerCache.remove(received.session.sessionId)
        } finally {
            pickerLock.unlock()
        }
        return ImportOutcome.ADDED
    }

    fun discard(received: ReceivedBundle) = inbox.discard(received)

    /** At app start: cleans up an import cut short. Returns whether a session came back. */
    fun clearStaging(): Boolean = inbox.clearStaging()

    /**
     * At app start, off the main thread: a session the app was killed in the middle of (no clean
     * stop) gets its recovery record and duration, as Android's start does (FBBD-71, audit BD-05).
     * Its samples are only read. Returns one line per session for the app's log, never throws:
     * a session that cannot be recovered is listed with why and left as it is.
     */
    @Suppress("TooGenericExceptionCaught") // Swift cannot catch a Kotlin exception; it must not cross.
    fun recoverInterrupted(): List<String> {
        val lines = mutableListOf<String>()
        try {
            store.recoverInterrupted { id, e -> lines += "$id not recovered: ${e.message}" }.forEach { r ->
                lines += "${r.id} recovered: ${r.sampleSets} sample sets to ${r.lastSampleMicros} us"
            }
        } catch (e: Exception) {
            lines += "recovery stopped: ${e.message}"
        }
        // A drive imported twice before FBBD-427 is listed once again; its extra imported copies go.
        try {
            store.removeCopies().forEach { lines += "$it removed: a copy of a drive listed twice" }
        } catch (e: Exception) {
            lines += "removing copies stopped: ${e.message}"
        }
        return lines
    }

    /**
     * Imports the VBO or RaceChrono CSV file at [path] as a new session (FBBD-164), as Android's
     * import does: the track is detected among the saved tracks and the built-in circuit list.
     * [onProgress] gets the bytes read so far and the file's size. Throws ImportFormatException,
     * with a message for the user, for a file that cannot be imported.
     */
    @Throws(Exception::class)
    fun importForeign(path: String, onProgress: (read: Long, total: Long) -> Unit): ImportedSession =
        foreign.importFile(path, path.substringAfterLast('/'), tracks(), circuits, onProgress)

    /**
     * The coach review of session [id] (FBBD-99), as Android's CueReviewRoute reads it: only its
     * events, so an hour at 25 Hz is not held in memory for them. A missing or damaged session has no
     * cues, never an error. Off the main thread.
     */
    // A session that cannot be read has no cues, whatever the reason.
    @Suppress("TooGenericExceptionCaught")
    fun cueReview(id: String): CoachReviewUi {
        val review = try {
            CueReview.of(store.read(id, samples = false).events)
        } catch (_: Exception) {
            CueReview(emptyList(), 0)
        }
        return CoachReviewUi(review.summary, review.notSaid, review.cues.map { it.card() })
    }

    /**
     * How many cues each listed session has, by id, for sessions with at least one (FBBD-99), as
     * Android's CoachedSessions: each session is read once and its count kept in base/coach by its id
     * and length. Off the main thread.
     */
    fun cueCounts(): Map<String, Int> {
        cueCountLock.lock()
        try {
            val known = readSmall(cueCountsFile)?.let(CueCountsText::decode) ?: mutableMapOf()
            val found = rememberCueCounts(sessions(), { it.id }, { it.durationMicros }, known, ::countCues)
            if (found.changed) {
                val dir = cueCountsFile.substringBeforeLast('/')
                NSFileManager.defaultManager.createDirectoryAtPath(dir, true, null, null)
                // Only a cache: a count that is not kept is read again next time.
                NSString.create(string = CueCountsText.encode(known))
                    .writeToFile(cueCountsFile, true, NSUTF8StringEncoding, null)
            }
            return found.counts
        } finally {
            cueCountLock.unlock()
        }
    }

    // A damaged session counts as no cues; it is never a crash.
    @Suppress("TooGenericExceptionCaught")
    private fun countCues(s: StoredSession): Int = try {
        CueReview.count(store.read(s.id, samples = false).events)
    } catch (_: Exception) {
        0
    }

    /**
     * Adds the demo replay at [replayPath] at the track in [trackPath] (the Android app's built-in
     * demos) as a finished session starting at [startUtcMillis], for the app's UI tests; see
     * DemoSessions. Returns the session's id.
     */
    @Throws(Exception::class)
    fun addDemo(replayPath: String, trackPath: String, startUtcMillis: Long): String =
        addDemo(replayPath, trackPath, startUtcMillis, coached = false)

    /** [addDemo] with the spoken coach on: the session has the coach's cues to review (FBBD-99). */
    @Throws(Exception::class)
    fun addCoachedDemo(replayPath: String, trackPath: String, startUtcMillis: Long): String =
        addDemo(replayPath, trackPath, startUtcMillis, coached = true)

    private fun addDemo(replayPath: String, trackPath: String, startUtcMillis: Long, coached: Boolean): String {
        val replay = checkNotNull(NSString.stringWithContentsOfFile(replayPath, NSUTF8StringEncoding, null)) {
            "cannot read $replayPath"
        }
        val track = checkNotNull(NSString.stringWithContentsOfFile(trackPath, NSUTF8StringEncoding, null)) {
            "cannot read $trackPath"
        }
        return DemoSessions.add(store, tracksRoot, replay, TrackJson.decode(track), startUtcMillis, coached)
    }

    /** The circuit list bundled with the app (circuits.json, as Android's), or none. */
    private val circuits: CircuitList by lazy {
        val path = NSBundle.mainBundle.pathForResource("circuits", "json")
        val text = path?.let { NSString.stringWithContentsOfFile(it, NSUTF8StringEncoding, null) }
        try {
            text?.let(CircuitList::decode) ?: CircuitList.Empty
        } catch (_: CircuitListException) {
            CircuitList.Empty
        }
    }
}

/** At most this many other sessions at the track give targets, newest first (as on Android). */
private const val MaxLineSessions = 20

/** Compare laps reads at most this many newest sessions, as Android's review (bounds memory). */
private const val MaxPickerSessions = 30

private data class PickerFile(val bytes: Long, val modified: Long)

/** As in Android's ReviewLaps, use file metadata without opening the video payloads. */
private fun pickerFiles(dir: String): Map<String, PickerFile> =
    CoreFiles.list(dir).filter { CoreFiles.isFile("$dir/$it") }.associateWith {
        val path = "$dir/$it"
        PickerFile(CoreFiles.size(path), CoreFiles.lastModifiedMillis(path))
    }

/** Of at most this many newest sessions at any track. */
private const val MaxScannedSessions = 60

private const val MillisPerSecond = 1000.0

/** The session's clip index in its video folder (Android's VideoIndex). */
private const val ClipIndexFile = "clips.json"

/** The log tag of the next-session focus, as Android's. */
private const val FocusTag = "SessionFocus"

private fun fileExists(path: String): Boolean = NSFileManager.defaultManager.fileExistsAtPath(path)

private fun readSmall(path: String): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

/** "29 Aug 2026 at 17:20" in the device's language, as Android's medium date and short time. */
internal fun sessionLabel(startUtcMillis: Long): String = NSDateFormatter().apply {
    dateStyle = NSDateFormatterMediumStyle
    timeStyle = NSDateFormatterShortStyle
}.stringFromDate(NSDate.dateWithTimeIntervalSince1970(startUtcMillis / MillisPerSecond))

/** What became of a received session: added to the list, or the one already here kept. */
enum class ImportOutcome { ADDED, KEPT }

private const val MillisPerSecondLong = 1000L
private const val MillisPerDay = 86_400_000L

/** Now, in UTC milliseconds, for when an exercise was picked. */
private fun nowUtcMillis(): Long = (NSDate().timeIntervalSince1970 * MillisPerSecond).toLong()
