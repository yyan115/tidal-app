package io.github.yyan115.opentune

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A mix or an artist radio that opens from Home is a long list of songs like a playlist, so it has
 * the same scrollbar and the same rows.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MixScrollbarTest {
    @get:Rule(order = -5)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal().apply {
        pages = { path, _ -> if (path == "pages/mix") radio(songs) else null }
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private var songs = 83

    private fun song(n: Int) =
        """{"id":${5_000 + n},"title":"Radio song $n","duration":215,"artists":[{"id":1,"name":"Radio artist"}],"album":{"id":9,"title":"Radio album"}}"""
    private fun radio(count: Int) = """{"id":"radio","title":"Artist Radio","rows":[
        {"modules":[{"id":"head","type":"MIX_HEADER","title":"","mix":{"id":"mix-radio","title":"Artist Radio","subTitle":"Radio artist and more","mixType":"ARTIST_MIX"}}]},
        {"modules":[{"id":"list","type":"TRACK_LIST","title":"","pagedList":{"limit":$count,"offset":0,"totalNumberOfItems":$count,"items":[${(1..count).joinToString(
        ",",
        transform = ::song
    )}]}}]}]}"""

    private fun open(count: Int) {
        songs = count
        compose.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
            model.open(
                Release("mix-radio-$count", "Artist Radio", "", null, type = ReleaseType.MIX)
            )
        }
        compose.scrollUntilThere("page-list", hasText("Radio song 1"), timeoutMillis = 20_000)
        compose.onNodeWithTag("page-list").performScrollToIndex(0)
    }
    private fun shown(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun exists(tag: String) =
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    // Fixes: Scrollbar missing on mixes and artist radios opened from Home
    @Test fun aRadioOfEightyThreeSongsHasAScrollbarThatMovesItAndNamesThePlaceOfASong() {
        open(83)
        compose.waitUntilWhileThePhoneRuns(5_000) { exists("fast-scroll") }
        compose.onNodeWithTag("page-list").performTouchInput { swipeUp() }
        compose.waitUntilWhileThePhoneRuns(5_000) { exists("fast-scroll-thumb") }
        compose.onNodeWithTag("page-list").performScrollToIndex(0)
        val height = compose.onNodeWithTag("fast-scroll").fetchSemanticsNode().size.height.toFloat()
        compose.onNodeWithTag("fast-scroll-thumb").performTouchInput {
            down(center)
            moveBy(Offset(0f, height / 2))
        }
        compose.waitForIdle()
        val place = compose.onAllNodes(
            hasText("", substring = true) and
                androidx.compose.ui.test.hasAnyAncestor(hasTestTag("fast-scroll-label")),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
            .single()
            .config[SemanticsProperties.Text]
            .single().text.toInt()
        assertTrue("The bubble names a song in the middle of the list: $place", place in 25..60)
        // The bubble names the first row that can be read: its middle lies below the top of the
        // list, and less than the height of a row below it. The list keeps rows that it does not
        // show, so only rows on the screen are looked at.
        val top = compose.onNodeWithTag("page-list").fetchSemanticsNode().boundsInRoot.top
        fun middle(number: Int) = compose.onAllNodes(
            hasText("%02d".format(number)),
            useUnmergedTree = true
        ).fetchSemanticsNodes().first { it.layoutInfo.isPlaced }.let {
            it.positionInRoot.y + it.size.height / 2f
        }
        val row = middle(place + 2) - middle(place + 1)
        assertTrue(
            "Song $place is the first that can be read: its middle is at ${middle(
                place
            )}, a row is $row high and the list starts at $top",
            middle(place) - top in -2f..row + 2f
        )
        compose.onNodeWithTag("fast-scroll-thumb").performTouchInput {
            moveBy(Offset(0f, height))
            up()
        }
        compose.waitForIdle()
        assertTrue("The end of the bar is the end of the list", shown("Radio song 83"))
    }

    @Test fun aScreenReaderMovesTheRadioThroughTheSlider() {
        open(83)
        compose.waitUntilWhileThePhoneRuns(5_000) { exists("fast-scroll") }
        compose.onNodeWithTag("fast-scroll").performSemanticsAction(SemanticsActions.SetProgress) {
            val _ = it(1f)
        }
        compose.waitUntilWhileThePhoneRuns(5_000) { shown("Radio song 83") }
    }

    @Test fun aShortMixHasNoScrollbar() {
        open(3)
        assertEquals(false, exists("fast-scroll"))
    }

    @Test fun everyRowHasItsNumberAndItsCover() {
        open(83)
        compose.onNodeWithTag("page-list").performScrollToIndex(10)
        assertTrue("The row of the tenth song has its number", shown("10"))
        assertTrue(
            "The rows have their covers",
            compose.onAllNodes(
                hasTestTag("track-artwork"),
                useUnmergedTree = true
            ).fetchSemanticsNodes().isNotEmpty()
        )
    }
}
