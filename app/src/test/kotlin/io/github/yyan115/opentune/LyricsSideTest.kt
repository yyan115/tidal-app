package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Lyrics
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LyricsPanel
import io.github.yyan115.opentune.ui.LyricsStatus
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The side at which lyrics without times begin. Their words decide it, and not the screen. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class LyricsSideTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val english = Lyrics(emptyList(), "A first line that is longer\nShort")
    private val hebrew = Lyrics(
        emptyList(),
        "שורה ראשונה ארוכה יותר\nקצר",
        rightToLeft = true
    )

    /** Whether the last line of [words] has ink in the left and in the right half of the text. */
    private fun lastLine(words: Lyrics): Pair<Boolean, Boolean> {
        val picture = compose.onNodeWithText(words.plain).captureToImage().toPixelMap()
        fun ink(columns: IntRange) = columns.any { x ->
            (picture.height / 2 until picture.height).any { y -> picture[x, y].red > 0.5f }
        }
        val middle = picture.width / 2
        return ink(0 until middle) to ink(middle until picture.width)
    }

    @Test fun everyLineBeginsAtTheSideOfTheWords() {
        PLAYER_SERVICES.forEach {
            shadowOf(ApplicationProvider.getApplicationContext<Application>())
                .declareActionUnbindable(it)
        }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        var screen by mutableStateOf(LayoutDirection.Ltr)
        var shown by mutableStateOf(english)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides screen) {
                OpenTuneTheme("dark") {
                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                        Box(Modifier.background(Color.Black)) {
                            val state = AppState(lyrics = shown, lyricsStatus = LyricsStatus.Ready)
                            LyricsPanel(state, model)
                        }
                    }
                }
            }
        }
        for (direction in LayoutDirection.entries) {
            for ((words, left) in listOf(english to true, hebrew to false)) {
                compose.runOnIdle {
                    screen = direction
                    shown = words
                }
                compose.waitForIdle()
                assertEquals("${words.plain} on $direction", left to !left, lastLine(words))
            }
        }
    }
}
