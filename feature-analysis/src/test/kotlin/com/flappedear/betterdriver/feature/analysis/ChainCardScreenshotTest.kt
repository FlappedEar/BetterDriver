package com.flappedear.betterdriver.feature.analysis

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.flappedear.betterdriver.core.ui.BetterDriverTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshot golden of why a corner's exit was slow (FBBD-518, UI-330 A, UI-331 A, UI-332 B): the
 * card under a corner's to-do in the Map tab, with the real Jastrząb T2 chain ([PreviewChain]), on
 * a phone's width. Goldens live in src/test/screenshots; screenshots.yml records them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi")
class ChainCardScreenshotTest {
    @Test
    fun chainCard() = captureRoboImage("src/test/screenshots/line_chain_card.png") {
        BetterDriverTheme(darkTheme = true) {
            Box(Modifier.background(MaterialTheme.colorScheme.background).padding(16.dp)) {
                Card { ChainCard(PreviewChain) }
            }
        }
    }
}
