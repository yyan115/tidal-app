package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A song that TIDAL refuses, and a song that TIDAL offers only as a preview of 30 seconds, end with
 * a short message that says what TIDAL did. The messages come from a fake TIDAL that answers the
 * request for the stream as the real one does without a subscription.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class RefusedSongMessagesTest {
    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val screen = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val song = Track("2200501", "Refused Walk", "Refused Artist", durationMs = 30_000)

    private val refused = "TIDAL refused the request. Your subscription may have ended."
    private val preview = "TIDAL sent only a 30-second preview. Your subscription may have ended."

    @Before fun prepare() {
        screen.runOnIdle {
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    autoplay = false,
                    downloadSaved = false,
                    downloadPlayed = false
                )
            }
        }
        screen.waitUntil(30_000) { !model.state.value.settings.offline }
        screen.awaitThePlayer(model)
    }

    @After fun clean() {
        tidal.refuse = null
        screen.runOnIdle { model.stopPlayback() }
    }

    private fun played(): String? {
        screen.runOnIdle { model.play(listOf(song), 0, "", shuffle = false) }
        screen.waitUntil(30_000) { model.state.value.playback.error != null }
        return model.state.value.playback.error
    }

    @Test fun aSongThatTidalRefusesEndsWithTheShortMessage() {
        tidal.refuse = "playbackinfopostpaywall" to 403
        assertEquals(refused, played())
    }

    @Test fun aSongThatTidalOffersOnlyAsAPreviewEndsWithTheShortMessage() {
        tidal.manifest = "unused: the answer is refused before the manifest is read"
        tidal.presentation = "PREVIEW"
        assertEquals(preview, played())
    }

    @Test fun theTextsOfTheTwoProblemsAreTheShortMessages() {
        assertEquals(
            refused,
            context.problemText(ServiceException(403, "x", Problem.HTTP_FORBIDDEN))
        )
        assertEquals(
            preview,
            context.problemText(ServiceException(403, "x", Problem.PREVIEW_ONLY))
        )
    }

    @Test fun aDownloadThatTidalRefusesShowsTheSameMessages() {
        assertEquals(refused, context.downloadErrorText("problem:HTTP_FORBIDDEN:403"))
        assertEquals(preview, context.downloadErrorText("problem:PREVIEW_ONLY:403"))
    }
}
