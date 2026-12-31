package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.AlbumHeader
import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.ListDownloadQuestion
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The page of a mix or a radio has the Download button of an album page: in the row of Play and
 * Shuffle, with the same size, and it queues the songs of the page.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MixDownloadTest {
    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val tidal = FakeTidal()

    @get:Rule(order = -2)
    val queue = EmptyDownloadQueue()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private val album = AlbumHeader(
        "header",
        "",
        Release("album-1", "An album", "Artist", null, type = ReleaseType.ALBUM),
        "Artist",
        "7",
        "2026",
        "",
        12,
        0,
        emptyList(),
        "",
        "",
        false
    )

    private fun show(page: PageData) {
        compose.setContent {
            val state by model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") {
                PageCase(page, model)
                // The question about a long list lies over the whole app, and not in the page.
                ListDownloadQuestion(state, model)
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(tag: String): Rect =
        compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    /** The three buttons stand in one row, and the Download button is as big as the Shuffle one. */
    private fun assertTheRow() {
        val play = bounds("play-all")
        val shuffle = bounds("shuffle-all")
        val download = bounds("download-all")
        assertEquals("Same height as Shuffle", shuffle.height, download.height, 1f)
        assertEquals("Same width as Shuffle", shuffle.width, download.width, 1f)
        assertEquals("In the row of Play", play.center.y, download.center.y, 1f)
        assertEquals(
            "The row spaces the buttons by 10 dp",
            10f * compose.density.density,
            download.left - shuffle.right,
            1f
        )
        assertTrue("After Shuffle", download.left > shuffle.right)
    }

    @Test fun anAlbumPageHasTheRow() {
        show(PageFixtures.page(album, PageFixtures.list(8, numbered = true)))
        assertTheRow()
    }

    @Test fun aMixPageHasTheSameRow() {
        show(PageFixtures.page(PageFixtures.mixHeader, PageFixtures.list(8)))
        assertTheRow()
    }

    private fun signedIn() {
        app.settings.update { it.copy(offline = false, downloadOnWifi = false) }
        compose.waitUntil(10_000) { !model.state.value.settings.offline }
    }

    private fun queued() = app.downloads.list.rows(0, 100).map { it.track.id }.toSet()

    @Test fun theButtonOfAMixQueuesItsSongs() {
        signedIn()
        show(PageFixtures.page(PageFixtures.mixHeader, PageFixtures.list(8)))
        compose.onNodeWithTag("download-all").performClick()
        compose.waitUntil(20_000) { queued().size == 8 }
        assertEquals(PageFixtures.songs(8).map { it.id }.toSet(), queued())
    }

    @Test fun aLongMixAsksFirstAndQueuesAfterTheAnswer() {
        signedIn()
        show(PageFixtures.page(PageFixtures.mixHeader, PageFixtures.list(15)))
        compose.onNodeWithTag("download-all").performClick()
        compose.waitUntilDisplayed(hasText("Download 15 songs?"))
        assertEquals("Nothing is queued before the answer", 0, queued().size)
        compose.onNode(hasText("Download") and hasClickAction()).performClick()
        compose.waitUntil(20_000) { queued().size == 15 }
        compose.onNodeWithText("Download 15 songs?").assertDoesNotExist()
    }

    @Test fun aMixWithoutSongsQueuesNothing() {
        signedIn()
        show(PageFixtures.page(PageFixtures.mixHeader))
        compose.onNodeWithTag("download-all").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(0, queued().size)
    }
}
