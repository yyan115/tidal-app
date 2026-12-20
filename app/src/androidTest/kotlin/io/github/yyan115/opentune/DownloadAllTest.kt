package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.DownloadAllButton
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Download button of a page is there from the first frame, and a download of more than ten songs asks first and says how many. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadAllTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val started = mutableListOf<String>()

    private fun songs(count: Int, onDevice: Int = 0) = (1..count).map {
        Track(
            "tidal-$it",
            "Song $it",
            "Artist",
            "Album",
            localUri = if (it <=
                onDevice
            ) {
                "content://stored/$it"
            } else {
                null
            }
        )
    }

    private fun show(tracks: List<Track>, aiAllowed: Boolean = true, onTitle: Boolean = false) {
        compose.setContent {
            OpenTuneTheme("dark") {
                androidx.compose.runtime.CompositionLocalProvider(
                    io.github.yyan115.opentune.ui.LocalAiGate provides
                        io.github.yyan115.opentune.ui.AiGate(aiAllowed)
                ) {
                    DownloadAllButton(tracks = { tracks }, onDownload = { list ->
                        started +=
                            list.map(Track::id)
                    }, onTitle = onTitle)
                }
            }
        }
    }

    @Test fun aLongListAsksAboutTheWholeListAndSkipsWhatIsOnTheDevice() {
        show(songs(600, onDevice = 40))
        compose.onNodeWithTag("download-all").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Download 560 songs?").assertExists()
        assertEquals("Nothing starts before the answer", 0, started.size)
        compose.onNodeWithText("Download").performClick()
        compose.waitForIdle()
        assertEquals(560, started.size)
        assertTrue(
            "The songs that were on the device are left out",
            started.none {
                it in
                    (1..40).map { n -> "tidal-$n" }
            }
        )
    }

    @Test fun theSmallButtonOfAListTitleAsksAboutALongListToo() {
        show(songs(14, onDevice = 2), onTitle = true)
        compose.onNodeWithTag("download-all").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Download 12 songs?").assertExists()
        compose.onNodeWithText("Download").performClick()
        compose.waitForIdle()
        assertEquals(12, started.size)
    }

    @Test fun aShortListStartsAtOnce() {
        show(songs(4))
        compose.onNodeWithTag("download-all").performClick()
        compose.waitForIdle()
        assertEquals(4, started.size)
    }

    @Test fun songsThatMayNotPlayAreLeftOutOfTheDownload() {
        // Every third song is marked as AI-generated: 4 of 12.
        val list = songs(12).mapIndexed { index, song ->
            if (index % 3 ==
                0
            ) {
                song.copy(ai = true)
            } else {
                song
            }
        }
        show(list, aiAllowed = false)
        compose.onNodeWithTag("download-all").performClick()
        compose.waitForIdle()
        assertEquals("Eight songs start without a question", 8, started.size)
        assertTrue(started.none { id -> list.first { it.id == id }.ai })
    }

    @Test fun markedSongsAreDownloadedWhileAiContentIsAllowed() {
        val list = songs(6).mapIndexed { index, song ->
            if (index % 3 ==
                0
            ) {
                song.copy(ai = true)
            } else {
                song
            }
        }
        show(list)
        compose.onNodeWithTag("download-all").performClick()
        compose.waitForIdle()
        assertEquals(6, started.size)
    }

    @Test fun tenSongsStartAtOnceWithoutAQuestion() {
        show(songs(10))
        compose.onNodeWithTag("download-all").performClick()
        compose.waitForIdle()
        assertEquals(10, started.size)
        compose.onAllNodes(
            hasText("Download", substring = true) and !hasClickAction()
        ).assertCountEquals(0)
    }

    @Test fun fifteenSongsAskFirstAndNameTheNumber() {
        show(songs(15))
        compose.onNodeWithTag("download-all").performClick()
        compose.waitUntilDisplayed(hasText("Download 15 songs?"))
        compose.onNodeWithText(
            "They download one at a time. You can stop them in the download queue."
        ).assertIsDisplayed()
        assertEquals("Nothing starts before the answer", 0, started.size)
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(0, started.size)
        compose.onNodeWithTag("download-all").performClick()
        compose.onNode(hasText("Download") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(15, started.size)
    }

    @Test fun songsThatAreAlreadyOnTheDeviceAreNotCounted() {
        show(songs(14, onDevice = 4))
        compose.onNodeWithTag("download-all").performClick()
        compose.waitForIdle()
        assertEquals("Ten songs are left, so there is no question", 10, started.size)
        assertTrue(started.none { it in (1..4).map { n -> "tidal-$n" } })
    }

    @Test fun theButtonIsOnThePageFromTheFirstFrameAndDoesNotMoveWhenTheSongsArrive() {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val release =
            Release(
                "tidal-playlist",
                "Pop hits",
                "TIDAL",
                null,
                type = io.github.yyan115.opentune.core.ReleaseType.PLAYLIST
            )
        val state =
            mutableStateOf(
                AppState(detail = release, detailTracks = emptyList(), detailLoading = true)
            )
        compose.setContent {
            OpenTuneTheme("dark") { DetailScreen(state.value, model, onMenu = { _, _ -> }) }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(
            "download-all"
        ).assertExists().assertIsNotEnabled().assertIsDisplayed()
        val loading = compose.onNodeWithTag("download-all").fetchSemanticsNode().boundsInRoot
        val play = compose.onNodeWithText("Play").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            state.value =
                state.value.copy(detailTracks = songs(12), detailLoading = false)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("download-all").assertIsEnabled()
        assertEquals(
            "The Download button stays where it was",
            loading,
            compose.onNodeWithTag("download-all").fetchSemanticsNode().boundsInRoot
        )
        assertEquals(
            "The Play button stays where it was",
            play,
            compose.onNodeWithText("Play").fetchSemanticsNode().boundsInRoot
        )
    }

    @Test fun theButtonStaysAndIsDisabledWhenEverySongIsOnTheDevice() {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val state =
            mutableStateOf(
                AppState(
                    detail = Release(
                        "tidal-playlist",
                        "Pop hits",
                        "TIDAL",
                        null,
                        type = io.github.yyan115.opentune.core.ReleaseType.PLAYLIST
                    ),
                    detailTracks = songs(3, onDevice = 3)
                )
            )
        compose.setContent {
            OpenTuneTheme("dark") { DetailScreen(state.value, model, onMenu = { _, _ -> }) }
        }
        compose.onNodeWithTag("download-all").assertExists().assertIsNotEnabled()
    }
}
