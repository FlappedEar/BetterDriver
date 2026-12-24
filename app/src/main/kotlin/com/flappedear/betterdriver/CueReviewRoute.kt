package com.flappedear.betterdriver

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.flappedear.betterdriver.coach.CueReview
import com.flappedear.betterdriver.coach.read
import com.flappedear.betterdriver.core.ui.effect.inBackground
import com.flappedear.betterdriver.core.ui.layout.LayoutSize
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.recording.Sessions
import com.flappedear.betterdriver.recording.sessionTitle
import com.flappedear.betterdriver.recording.sessionsDir
import com.flappedear.betterdriver.recording.tracksDir
import com.flappedear.betterdriver.shell.CueReviewScreen
import com.flappedear.betterdriver.timing.track.TrackStore
import kotlinx.coroutines.Dispatchers

/** The cue review destination, [Routes.CueReviewPattern]. */
internal fun NavGraphBuilder.cueReview(nav: NavHostController, padding: PaddingValues, layout: LayoutSize) {
    composable(
        Routes.CueReviewPattern,
        arguments = listOf(navArgument(Routes.SessionIdArg) { type = NavType.StringType }),
    ) { e ->
        val id = e.arguments?.getString(Routes.SessionIdArg).orEmpty()
        Box(Modifier.padding(padding)) { CueReviewRoute(nav, id, layout) }
    }
}

/**
 * The cue review of session [id] (FBBD-99), opened from its card. Only the session's events are read, so
 * an hour at 25 Hz is not held in memory for them, unless a cue asked for brake to throttle: the time
 * between the pedals then comes from the whole session's analysis (FBBD-556). All off the main thread.
 */
@Composable
internal fun CueReviewRoute(nav: NavHostController, id: String, layout: LayoutSize) {
    val context = LocalContext.current
    val review by produceState<CueReview?>(null, id) {
        value = inBackground(Dispatchers.Default) {
            CueReview.read(SessionStore(sessionsDir(context)), id) { TrackStore(tracksDir(context)).all() }
        }
    }
    val title = Sessions.get(context).list.firstOrNull { it.id == id }?.let(::sessionTitle).orEmpty()
    CueReviewScreen(title, review, onBack = { nav.popBackStack() }, layout = layout)
}

