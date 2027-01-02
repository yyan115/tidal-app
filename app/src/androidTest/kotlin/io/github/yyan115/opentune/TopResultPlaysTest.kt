package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * A listener types a search and taps the song under "Top result". That song plays, also when
 * another song on the phone matches the search as well and stands first in the list.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TopResultPlaysTest {
    private fun found(id: Int, title: String) =
        """{"id":$id,"title":"$title","duration":30,"artists":[{"id":1,"name":"Artist"}]}"""

    /** TIDAL names the song 7 as the top result, and it is the second one of the list. */
    private val answer = """{"tracks":{"items":[${found(5, "Hello again")},${found(7, "Hello")}]},
        "topHit":{"type":"TRACKS","value":${found(7, "Hello")}}}"""
    private val tidal = FakeTidal().apply { more = { if (it == "search") answer else null } }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val file by lazy { File(app.filesDir, "top-result.flac") }

    /** Two songs are on the phone: one that matches the search, and the one that TIDAL names. */
    private val songs = object : ExternalResource() {
        override fun before() {
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            val sound = Uri.fromFile(file).toString()
            app.library.save(
                Track("7", "Hello", "Artist", durationMs = 30_000, localUri = sound, addedAt = 1)
            )
            app.library.save(
                Track("local:goodbye", "Hello Goodbye", "Artist", localUri = sound, addedAt = 2)
            )
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false)
            }
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(songs).around(screen)
        .around(ClosedKeyboard())
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]

    @After fun clean() {
        val _ = file.delete()
    }

    // Fixes: Another song playing after a tap on the top search result
    @Test fun theSongUnderTopResultPlaysAndNotAnotherMatchOnThePhone() {
        val search = app.getString(R.string.nav_search)
        screen.onNode(hasText(search) and hasClickAction()).performClick()
        screen.onNode(hasSetTextAction()).performTextInput("hello")
        val top = app.getString(R.string.search_top_result)
        // The label is in capitals.
        // The songs of the phone are in the search once the library has been read.
        screen.waitUntil(20_000) {
            model.state.value.library.read &&
                screen.onAllNodes(hasText(top, ignoreCase = true)).fetchSemanticsNodes()
                    .isNotEmpty()
        }
        // The same song stands again among the tracks below the top result.
        screen.onAllNodes(hasText("Hello") and hasClickAction()).onFirst().performClick()
        screen.waitUntil(20_000) { model.state.value.playback.track != null }
        val playback = model.state.value.playback
        assertEquals("7", playback.track?.id)
        assertEquals(listOf("local:goodbye", "7", "5"), playback.queue.map(Track::id))
        screen.waitUntil(20_000) { model.state.value.playback.playing }
        assertEquals("Hello", model.state.value.playback.track?.title)
    }
}
