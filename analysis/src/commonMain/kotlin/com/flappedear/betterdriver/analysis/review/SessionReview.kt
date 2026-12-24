package com.flappedear.betterdriver.analysis.review

import com.flappedear.betterdriver.analysis.SessionAnalysis
import com.flappedear.betterdriver.analysis.analyzeSession
import com.flappedear.betterdriver.analysis.coaching.CoachedSession
import com.flappedear.betterdriver.analysis.coaching.CoachingHistoryStore
import com.flappedear.betterdriver.analysis.coaching.SessionCoaching
import com.flappedear.betterdriver.analysis.coaching.keepCoachingHistory
import com.flappedear.betterdriver.analysis.coaching.originOf
import com.flappedear.betterdriver.analysis.compare.ChartPoint
import com.flappedear.betterdriver.analysis.compare.compareLaps
import com.flappedear.betterdriver.analysis.data.TelemetrySession
import com.flappedear.betterdriver.analysis.focus.NextSessionPlan
import com.flappedear.betterdriver.analysis.focus.nextSessionPlan
import com.flappedear.betterdriver.analysis.identity.analyzeKeepingIdentity
import com.flappedear.betterdriver.analysis.learning.SessionLearning
import com.flappedear.betterdriver.analysis.learning.sessionLearning
import com.flappedear.betterdriver.analysis.line.LinePlan
import com.flappedear.betterdriver.analysis.line.LineSession
import com.flappedear.betterdriver.analysis.line.analyzeLine
import com.flappedear.betterdriver.analysis.line.linePlan
import com.flappedear.betterdriver.analysis.map.DriveMap
import com.flappedear.betterdriver.analysis.map.GgTrace
import com.flappedear.betterdriver.analysis.map.driveMap
import com.flappedear.betterdriver.analysis.map.sessionGg
import com.flappedear.betterdriver.analysis.recorded.telemetrySessionOf
import com.flappedear.betterdriver.analysis.runs.findAccelerationRuns
import com.flappedear.betterdriver.analysis.segments.FlaggableCorner
import com.flappedear.betterdriver.analysis.segments.TrackSegmentType
import com.flappedear.betterdriver.analysis.segments.flaggableCorners as cornersToFlag
import com.flappedear.betterdriver.analysis.summary.EarlierSessions
import com.flappedear.betterdriver.analysis.summary.SessionProgress
import com.flappedear.betterdriver.analysis.summary.progressAgainst
import com.flappedear.betterdriver.analysis.takeaways.DriveTakeaways
import com.flappedear.betterdriver.analysis.takeaways.driveTakeaways
import com.flappedear.betterdriver.feature.analysis.AccelerationUi
import com.flappedear.betterdriver.feature.analysis.AnalysisUi
import com.flappedear.betterdriver.feature.analysis.CarUi
import com.flappedear.betterdriver.feature.analysis.CornerLapsUi
import com.flappedear.betterdriver.feature.analysis.LineUi
import com.flappedear.betterdriver.feature.analysis.accelerationUi
import com.flappedear.betterdriver.feature.analysis.analysisUi
import com.flappedear.betterdriver.feature.analysis.defaultComparedLap
import com.flappedear.betterdriver.feature.analysis.lineUi
import com.flappedear.betterdriver.feature.analysis.mapUi
import com.flappedear.betterdriver.feature.analysis.wholeDriveCar
import com.flappedear.betterdriver.feature.analysis.withCar
import com.flappedear.betterdriver.feature.analysis.withHeartRate
import com.flappedear.betterdriver.recorder.RecorderEvent
import com.flappedear.betterdriver.recorder.log.HeartRateLogIds
import com.flappedear.betterdriver.recorder.store.SessionData
import com.flappedear.betterdriver.recorder.video.VideoClip
import com.flappedear.betterdriver.recorder.video.VideoTimeline
import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.live.Fix
import com.flappedear.betterdriver.timing.live.toFix
import com.flappedear.betterdriver.timing.track.Track
import com.flappedear.betterdriver.timing.track.TrackRevision
import com.flappedear.betterdriver.timing.track.trackAlong

/** The saved track id a session's "track" event names ("saved <id> rev <n> <name>"), or null. */
fun savedTrackId(events: List<RecorderEvent>): String? {
    val words = events.firstOrNull { it.kind == "track" }?.text?.split(' ') ?: return null
    return words.getOrNull(1)?.takeIf { words.first() == "saved" }
}

/**
 * The track whose start/finish line [data] is analysed against: the saved track the session
 * recorded when it started, else the nearest saved track with a line whose radius reaches the
 * session's first position, else the first such track the session drove into (it started away
 * from the track, or the track was made from it afterwards, FBBD-151). The track's current lines
 * are used, so a line set after the session still works. Android and iOS pick it the same way.
 */
fun trackFor(data: SessionData, saved: List<Track>): Track? =
    recordedTrack(data, saved) ?: trackAlong(sessionPositions(data), saved.filter { it.timeable })

/**
 * The saved track with a line that [data] recorded when it started, or null: [trackFor]'s first
 * choice, from the session's events alone, so a session read without its samples is enough (FBBD-393).
 */
fun recordedTrack(data: SessionData, saved: List<Track>): Track? =
    savedTrackId(data.events)?.let { id -> saved.firstOrNull { it.timeable && it.id == id } }

/** The session's positions in time order; fixes a receiver reports without a position are left out. */
fun sessionPositions(data: SessionData): Sequence<GeoPoint> = sessionFixes(data).asSequence()
    .mapNotNull { runCatching { GeoPoint(it.lat, it.lon) }.getOrNull() }

/** The session's fixes in time order. */
fun sessionFixes(data: SessionData): List<Fix> =
    data.sampleSets.sortedBy { it.tMicros }.mapNotNull { it.toFix() }

/**
 * What the summary shows of the whole session, laps or not, as Android's analysis loads it: the
 * quickest acceleration runs (FBBD-154) and the G-G diagram of the whole session, each null without.
 * [drive] is the whole drive on the map with its speed and figures when the session has no timed lap
 * (FBBD-342); null with laps or without positions. [car] is the Car tab over the whole drive (UI-162 A),
 * as Android's analysis shows it for a session without a counted lap; null when nothing was recorded.
 */
data class WholeSession(
    val acceleration: AccelerationUi?,
    val gForces: GgTrace?,
    val drive: DriveMap? = null,
    val car: CarUi? = null,
)

/** The heart rate strap a session names ("address=<address> name=<name>"), or null. */
fun heartRateStrap(events: List<RecorderEvent>): String? =
    events.firstOrNull { it.kind == HeartRateLogIds.DEVICE }?.text?.substringAfter("name=", "")?.ifEmpty { null }

private fun wholeSession(session: TelemetrySession, drive: DriveMap?, data: SessionData) =
    WholeSession(
        accelerationUi(findAccelerationRuns(session)),
        sessionGg(session),
        drive,
        wholeDriveCar(session, heartRateStrap(data.events)),
    )

/** One timed lap as the review lists it. */
data class ReviewLap(
    val number: Int,
    val seconds: Double,
    /** Behind the fastest lap, in seconds; 0 for the fastest and for laps that do not count. */
    val deltaSeconds: Double,
    val fastest: Boolean,
    /** Whether it counts for best, theoretical best and the line (an out lap or a cut does not). */
    val counts: Boolean,
)

/** What the iPad review shows of one session (FBBD-331), worked out by the shared core as on Android. */
data class SessionReview(
    val track: Track?,
    val laps: List<ReviewLap>,
    val bestLapSeconds: Double?,
    val theoreticalBestSeconds: Double?,
    /** Where to find time (FBBD-306): the Map tab's corners, as Android shows them; null without a line. */
    val line: LineUi? = null,
)

/** A corner on the lap's distance axis, shaded behind the Compare charts; it may wrap past the line. */
data class ReviewBand(val name: String, val startMeters: Double, val endMeters: Double) {
    fun contains(meters: Double) = if (endMeters >= startMeters) {
        meters in startMeters..endMeters
    } else {
        meters >= startMeters || meters <= endMeters
    }
}

/**
 * The Compare tab (FBBD-102): lap [otherNumber] against the fastest lap [referenceNumber] by
 * distance, as Android draws it. [delta] is the other lap's time minus the fastest's (positive:
 * behind), the speeds are km/h; each list holds runs of continuous coverage.
 */
data class ReviewCompare(
    val referenceNumber: Int,
    val otherNumber: Int,
    /** Index of the other lap among the timed laps (as [SessionReview.laps]). */
    val otherIndex: Int,
    val lengthMeters: Double,
    val delta: List<List<ChartPoint>>,
    val referenceSpeed: List<List<ChartPoint>>,
    val otherSpeed: List<List<ChartPoint>>,
    val corners: List<ReviewBand>,
)

/**
 * A reviewed session: its [review], and its analysis kept so another lap can be compared without
 * analysing the session again. [linePlan] is the track's line plan made from it (FBBD-306), which
 * the app keeps for the next session's coach as Android does; null without one. [drive] is the whole
 * drive on the map with its speed and figures when the session has no timed lap (FBBD-342), as
 * Android's no-laps analysis shows it; null with laps or without positions.
 */
@Suppress("TooManyFunctions") // Everything the iOS review asks of one analysed session.
class ReviewedSession internal constructor(
    val review: SessionReview,
    private val analysis: SessionAnalysis?,
    private val session: TelemetrySession?,
    private val data: SessionData? = null,
    val linePlan: LinePlan? = null,
    /** The whole session's acceleration runs, G-forces and, without laps, its drive. */
    val whole: WholeSession = WholeSession(null, null),
) {
    /** The whole drive on the map when the session has no timed lap (FBBD-342); null with laps. */
    val drive: DriveMap? get() = whole.drive

    /** The corners the driver can flag for the spoken coach (FBBD-148, FBBD-363); none without laps. */
    val flaggableCorners: List<FlaggableCorner> get() = analysis?.let(::cornersToFlag).orEmpty()

    /** The track's corner identity when the analysis's corners are the track's (FBBD-172); else null. */
    val identity: TrackRevision? get() = analysis?.let { a -> a.identity?.takeIf { a.identified } }

    /** The session's events (coach cues and focus among them); none when it was not read. */
    val events: List<RecorderEvent> get() = data?.events.orEmpty()

    /** What the session recommends working on next (FBBD-20), as Android keeps it; null without laps. */
    val focusPlan: NextSessionPlan? get() = analysis?.let { nextSessionPlan(it) }

    /**
     * The brake-to-throttle gap and the time of each corner's section (FBBD-417, FBBD-419), for the
     * exercises proposed after it (FBBD-418) and the result of the one worked on in it.
     */
    val learning: SessionLearning? get() = analysis?.let { sessionLearning(it) }

    /**
     * What to take away from the drive, corner by corner (FBBD-531): problems, whether they came back,
     * the best pass and the one lesson; null without corners.
     */
    val takeaways: DriveTakeaways? by lazy { analysis?.let(::driveTakeaways) }

    /** When the session started, UTC; null when it was not read. */
    val startUtcMillis: Long? get() = data?.info?.startUtcMillis

    /**
     * Keeps this session's record in the coaching history [store] (FBBD-180), as Android's analysis
     * screen does, with what the coach did ([coached], from its events), and returns what its summary
     * shows of the history (FBBD-364). [trackKept] says whether its track is still saved when the
     * record is written. Nothing for a session at no saved track or whose corners are not the track's.
     */
    @Suppress("ReturnCount") // Each missing piece leaves the history out.
    fun keepCoaching(
        store: CoachingHistoryStore,
        coached: CoachedSession,
        trackKept: (String) -> Boolean = { true },
    ): SessionCoaching {
        val analysis = analysis ?: return SessionCoaching()
        val data = data ?: return SessionCoaching()
        val trackId = review.track?.id ?: return SessionCoaching()
        return keepCoachingHistory(
            store, trackId, data.id, data.info.startUtcMillis, analysis, coached, originOf(data.info),
            trackKept = { trackKept(trackId) },
        )
    }

    /** The fastest lap against the second fastest counted lap, as Android opens Compare; or null. */
    fun defaultCompare(): ReviewCompare? = analysis?.let(::defaultComparedLap)?.let(::compare)

    /**
     * Android's analysis screen model of the session (sectors, corner details, Car tab, ...), with
     * timed lap [otherIndex] compared against the fastest; null without a counted lap.
     */
    fun screen(otherIndex: Int): AnalysisUi? = screenOf(otherIndex)

    /** As [screen], with the lap Android compares when the screen opens. */
    fun defaultScreen(): AnalysisUi? = screenOf(analysis?.let(::defaultComparedLap))

    private fun screenOf(otherIndex: Int?): AnalysisUi? {
        val analysis = analysis ?: return null
        val session = checkNotNull(session)
        val fastest = analysis.laps.fastestLapIndex
        val comparison = if (fastest != null && otherIndex != null) {
            compareLaps(analysis, session, fastest, otherIndex)
        } else {
            null
        }
        // As Android's analysis screen: the strap's heart rate, then the whole session's runs and G-forces.
        val strap = data?.let { heartRateStrap(it.events) }
        return analysisUi("", analysis, comparison)
            ?.let { withHeartRate(it, analysis, session, strap) }
            ?.let { withCar(it, analysis, session, strap) }
            // The Map tab's Laps view (FBBD-149): the compared lap on the map, as Android's analysis reads it.
            ?.copy(
                acceleration = whole.acceleration,
                gForces = whole.gForces,
                map = mapUi(analysis, session, comparison),
            )
    }

    /**
     * The fastest lap against timed lap [otherIndex] on video, as Android's lap review opens on them
     * (FBBD-93): the review's laps are matched to the analysis's by their start. The video is the
     * session's clips, from its events and its clip index [indexed], with files [present] in [dir]
     * (see [LapVideoSource.of]). Null when the review does not have both laps.
     */
    fun videoReview(
        otherIndex: Int,
        indexed: List<VideoClip>,
        dir: String,
        present: (String) -> Boolean,
    ): LapVideoReview? = analysis?.laps?.fastestLapIndex?.let { lapsOnVideo(it, otherIndex, indexed, dir, present) }

    /**
     * Timed laps [aIndex] against [bIndex] on video, as Android's lap review opens two passes of a
     * corner side by side (FBBD-153); otherwise as [videoReview].
     */
    fun lapsOnVideo(
        aIndex: Int,
        bIndex: Int,
        indexed: List<VideoClip>,
        dir: String,
        present: (String) -> Boolean,
    ): LapVideoReview? {
        val analysis = analysis
        val laps = reviewLapsOf(data, review.track)
        val a = analysis?.let { laps?.of(it, aIndex) }
        val b = analysis?.let { laps?.of(it, bIndex) }
        val source = sessionVideoSource(data, indexed, dir, present)
        val runs = review.track?.pointToPoint == true
        if (a == null || b == null) return null
        return LapVideoReview(VideoLap(a, source, runs), VideoLap(b, source, runs))
    }

    /**
     * Every counted pass through corner [cornerId] (FBBD-93, FBBD-153), with its traces and its
     * clip of the session's video (as [videoReview] reads it), as Android's Corner laps screen; null
     * without a counted lap.
     */
    fun everyPass(
        cornerId: String,
        indexed: List<VideoClip>,
        dir: String,
        present: (String) -> Boolean,
    ): CornerLapsUi? = analysis?.let {
        val video = sessionVideoSource(data, indexed, dir, present)
        everyPassOf(it, session, cornerId, reviewLapsOf(data, review.track), video)
    }

    /** Where the lap review of two passes through corner [cornerId] starts, as a share of the lap. */
    fun reviewStart(cornerId: String): Double? = analysis?.let { cornerReviewStart(it, cornerId) }

    /**
     * This session against the [earlier] sessions at its track, as Android's summary shows it
     * (FBBD-122, FBBD-175, [progressAgainst]). Null when the session is at no track.
     */
    fun progress(earlier: EarlierSessions): SessionProgress? = analysis?.let { progressAgainst(it, earlier) }

    /** The fastest lap against timed lap [otherIndex]; null without a fastest lap or an axis. */
    fun compare(otherIndex: Int): ReviewCompare? {
        val analysis = analysis ?: return null
        val fastest = analysis.laps.fastestLapIndex
        val comparison = fastest?.let { compareLaps(analysis, checkNotNull(session), it, otherIndex) }
        return comparison?.let {
            val laps = analysis.laps.timedLaps
            ReviewCompare(
                referenceNumber = laps[it.referenceIndex].number,
                otherNumber = laps[it.otherIndex].number,
                otherIndex = it.otherIndex,
                lengthMeters = it.lengthMeters,
                delta = it.delta,
                referenceSpeed = it.referenceSpeed,
                otherSpeed = it.otherSpeed,
                corners = cornerBands(analysis),
            )
        }
    }
}

/** The corners of [analysis], as Android shades them behind its charts. */
private fun cornerBands(analysis: SessionAnalysis) = analysis.segments?.segments.orEmpty()
    .filter { it.type == TrackSegmentType.Corner }
    .map { ReviewBand(it.name, it.startProgressMeters, it.endProgressMeters) }

/**
 * Reviews [data] (session [SessionData.id]) at the track it was driven on, among [tracks] (see
 * [trackFor]). [others] gives the other sessions at that track, read one at a time, whose passes
 * set the targets of where to find time, as on Android (LineSessions).
 */
fun reviewOf(
    data: SessionData,
    tracks: List<Track>,
    others: (Track) -> Sequence<LineSession> = { emptySequence() },
): SessionReview = reviewSession(data, tracks, others = others).review

/**
 * As [reviewOf], keeping the analysis for [ReviewedSession.compare]. With [keepIdentity] the track's
 * corner identity made or revised by the analysis is stored, as Android's analyzeAtTrack stores it
 * (FBBD-172): it gets the track's id, the identity expected and the one made, and returns the one
 * stored (see analyzeKeepingIdentity), so the session's coaching history record (FBBD-364) is kept
 * under the corners the track keeps.
 */
fun reviewSession(
    data: SessionData,
    tracks: List<Track>,
    keepIdentity: ((trackId: String, expected: TrackRevision?, made: TrackRevision) -> TrackRevision?)? = null,
    others: (Track) -> Sequence<LineSession> = { emptySequence() },
): ReviewedSession {
    val track = trackFor(data, tracks)
    if (track == null) {
        val untimed = telemetrySessionOf(data, null)
        return ReviewedSession(
            SessionReview(null, emptyList(), null, null), null, null,
            whole = wholeSession(untimed, driveMap(untimed), data),
        )
    }
    val session = telemetrySessionOf(data, track)
    val analysis = if (keepIdentity == null) {
        analyzeSession(session, identity = track.identity)
    } else {
        analyzeKeepingIdentity(session, track.identity, data.info.startUtcMillis) { expected, made ->
            keepIdentity(track.id, expected, made)
        }
    }
    val fastest = analysis.laps.fastestLapIndex
    val laps = analysis.laps.timedLaps.mapIndexed { i, lap ->
        ReviewLap(lap.number, lap.durationSeconds, lap.deltaToBestSeconds, i == fastest, lap.referenceEligible)
    }
    val origin = analysis.axis?.origin
    val plan = origin?.let { analyzeLine(analysis, session, others(track)) }?.let {
        val identity = analysis.identity?.number?.takeIf { analysis.identified }
        linePlan(it, origin, track.id, data.id, data.info.startUtcMillis, identity).at(track)
    }
    val line = plan?.let { lineUi(it, data.id) }
    val review = SessionReview(
        track,
        laps,
        fastest?.let { analysis.laps.timedLaps[it].durationSeconds },
        analysis.theoreticalBest?.totalSeconds,
        line,
    )
    // A session at the track with no complete lap is still seen on the map (FBBD-342).
    val drive = if (laps.isEmpty()) driveMap(session) else null
    return ReviewedSession(review, analysis, session, data, plan, wholeSession(session, drive, data))
}
