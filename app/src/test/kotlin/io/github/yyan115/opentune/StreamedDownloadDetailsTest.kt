package io.github.yyan115.opentune

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.ui.LocalPlaybackPosition
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PagesViewModel
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The audio details tell where the song that is heard comes from. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class StreamedDownloadDetailsTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val folder = TemporaryFolder()

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule(order = 3)
    val stage = ServiceStage()

    private fun text(id: Int) = stage.app.getString(id)

    private fun tap(what: SemanticsMatcher) {
        stage.until("$what") {
            compose.waitForIdle()
            compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(what).performClick()
    }

    @Test fun aDownloadThatIsStreamedIsNotCalledDownloaded() {
        val tone = Songs(folder.newFolder(), count = 1, seconds = 60)
        StreamingTidal(tone.file(tone.tracks[0].id).readBytes()).connect(stage.app)
        val song = StreamingTidal.songs(1)[0]
        val card = File(folder.root, "card/${song.id}.flac")
        val away = song.copy(localUri = Uri.fromFile(card).toString())
        stage.app.library.save(away)
        stage.app.settings.update {
            it.copy(welcomeDone = true, setupPending = false, checkUpdates = false)
        }
        // The usual maker of the models keeps the app of the first test of the run.
        val _ = ViewModelProvider(
            compose.activity,
            ViewModelProvider.AndroidViewModelFactory(stage.app)
        )[PagesViewModel::class.java]
        stage.play(listOf(away))
        compose.setContent {
            val state by stage.model.state.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalPlaybackPosition provides stage.model.position) {
                OpenTuneTheme("dark") { OpenTuneRoot(stage.model, state) }
            }
        }
        tap(hasTestTag("mini-player"))
        tap(hasContentDescription(text(R.string.player_source_details)))
        stage.until("the sheet") {
            compose.waitForIdle()
            compose.onAllNodes(hasTestTag("source-origin")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasTestTag("source-origin"))
            .assertTextEquals(text(R.string.source_origin_stream))
    }
}
