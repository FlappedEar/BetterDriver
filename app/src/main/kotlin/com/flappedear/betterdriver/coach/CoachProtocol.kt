package com.flappedear.betterdriver.coach

import android.content.Context
import com.flappedear.betterdriver.analysis.coaching.CoachingHistoryStore
import com.flappedear.betterdriver.analysis.line.DayPlanStore
import com.flappedear.betterdriver.analysis.line.LinePlanStore
import com.flappedear.betterdriver.timing.live.Fix
import java.io.File

/**
 * Messages between the recorder process and [CoachService], which runs in its own process
 * (`:coach`, FBBD-98). The recorder binds to the coach for each recording and sends it the session,
 * the detected track and every fix; the coach sends back events to log and its line for the track
 * screen ([com.flappedear.betterdriver.recording.RecorderProtocol.MSG_COACH_EVENT] and
 * [com.flappedear.betterdriver.recording.RecorderProtocol.MSG_COACH_STATUS]).
 */
internal object CoachProtocol {
    /** Recorder to coach: a recording began. msg.replyTo is where the coach reports. */
    const val MSG_SESSION = 1

    /** Recorder to coach: where the recording is; [TRACK_ID] is absent when not at a saved track. */
    const val MSG_TRACK = 2

    /** Recorder to coach: one fix. */
    const val MSG_FIX = 3

    const val SESSION = "session"
    const val START_NANOS = "startNanos"
    const val TRACK_ID = "trackId"

    /** One bounded message (at most 192 KiB) instead of up to 8192 separate binder calls. */
    const val APPROACH = "approach"
    private const val Fields = 3

    fun pack(fixes: List<Fix>): DoubleArray = DoubleArray(fixes.size * Fields).also { values ->
        fixes.forEachIndexed { index, fix ->
            val start = index * Fields
            values[start] = fix.tMicros.toDouble()
            values[start + 1] = fix.lat
            values[start + 2] = fix.lon
        }
    }

    fun unpack(values: DoubleArray?): List<Fix> = if (values == null) emptyList() else {
        List(values.size / Fields) { index ->
            val start = index * Fields
            Fix(values[start].toLong(), values[start + 1], values[start + 2])
        }
    }

    const val T_US = "t"
    const val LAT = "lat"
    const val LON = "lon"

    /** Km/h, or NaN when the receiver gave none. */
    const val SPEED = "speed"

    /** How long before [T_US] the fix was taken, in µs; 0 or absent when not known (FBBD-229). */
    const val FIX_AGE_US = "fixAge"

    /** The pedal in percent at the fix (FBBD-307); NaN without a recent one. */
    const val THROTTLE = "throttle"

    /** The steering wheel in degrees, positive left, at the fix (FBBD-321); NaN without a recent one. */
    const val STEERING = "steering"

    /** The engine speed at the fix (FBBD-326); NaN without a recent one. */
    const val RPM = "rpm"

    /** In a coach report: event time on the session clock, kind and text. */
    const val EVENT_KIND = "kind"
    const val EVENT_TEXT = "text"

    /** In a status report: the coach line's corner label and text, each absent when empty. */
    const val STATUS_CORNER = "corner"
    const val STATUS_TEXT = "statusText"

    /** In a status report: true when the coach line shows a praise (FBBD-243). */
    const val STATUS_PRAISE = "praise"

    /** In a status report: true when the coach line shows a cue not done yet (UI-173 A), drawn grey. */
    const val STATUS_DIM = "dim"
}

/** Coach files: settings, and the per-track references with their session index. */
internal fun coachDir(context: Context) = File(context.filesDir, "coach")

internal fun coachSettings(context: Context) = CoachSettingsStore(File(coachDir(context), "settings.properties").path)

internal fun coachReferencesDir(context: Context) = File(coachDir(context), "references")

/** The corners picked in the lap analysis for the coach, one file per track (FBBD-148). */
internal fun coachPicks(context: Context) = CoachPicksStore(File(coachDir(context), "picks").path)

/** The next-session focus of each analysed session (FBBD-20), by track. */
internal fun sessionFocusStore(context: Context) = SessionFocusStore(File(coachDir(context), "focus").path)

/**
 * The coaching history (FBBD-180): per track and analysed session, what was driven through each
 * corner and what it recommended next. With the coach's files, so a backup carries it.
 */
internal fun coachingHistoryStore(context: Context) = CoachingHistoryStore(File(coachDir(context), "history").path)

/**
 * The line plan of each track (FBBD-306): where the time is and the target through each corner, for
 * the Map tab, the coach and the 3D export. With the coach's files, so a backup carries it.
 */
internal fun linePlanStore(context: Context) = LinePlanStore(File(coachDir(context), "lines").path)

/**
 * The plan of each track day (FBBD-315): the day's focus corners, for the coach's first session of
 * the next day there (UI-214 B) and that day's proof. With the coach's files, so a backup carries it.
 */
internal fun dayPlanStore(context: Context) = DayPlanStore(File(coachDir(context), "days").path)
