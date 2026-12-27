package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.OpenPages
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.ScreenStack
import io.github.yyan115.opentune.ui.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screen that is shown, and the screens that are kept below it, for every combination of the
 * state of the navigation.
 */
class ScreenStackTest {
    private val destinations = listOf("home", "search", "library", "device")
    private val settingsPages = listOf<SettingsPage?>(null) + SettingsPage.entries

    /** An address opens a page of TIDAL, and "local:" and a number a playlist of the device. */
    private fun opened(vararg pages: String) = pages.fold(OpenPages()) { open, name ->
        if (name.startsWith("local:")) {
            open.open(Release(name, name, "", type = ReleaseType.PLAYLIST))
        } else {
            open.open(PageRoute(name))
        }
    }
    private val openLists = listOf(
        opened(),
        opened("local:1"),
        opened("artist/1"),
        opened("artist/1", "local:1"),
        opened("local:1", "artist/1"),
        opened("artist/1", "album/2"),
        opened("artist/1", "album/2", "artist/1"),
        opened("local:1", "artist/1", "local:1")
    )

    private fun everyCombination(
        check: (
            destination: String,
            settingsOpen: Boolean,
            page: SettingsPage?,
            downloads: Boolean,
            opened: OpenPages
        ) -> Unit
    ) {
        for (destination in destinations) {
            for (settingsOpen in listOf(false, true)) {
                for (page in settingsPages) {
                    for (downloads in listOf(false, true)) {
                        for (opened in openLists) {
                            check(destination, settingsOpen, page, downloads, opened)
                        }
                    }
                }
            }
        }
    }

    @Test fun theScreenThatIsShownIsAlwaysOnTheStack() = everyCombination {
            destination,
            settingsOpen,
            page,
            downloads,
            opened
        ->
        val top = ScreenStack.top(destination, settingsOpen, page, downloads, opened)
        val onStack =
            ScreenStack.onStack(destinations, settingsOpen, page, downloads, opened)
        assertTrue(
            "$top is shown but not kept ($destination, $settingsOpen, $page, $downloads, $opened)",
            top in onStack
        )
    }

    @Test fun theMainScreensAreAlwaysOnTheStack() = everyCombination {
            _,
            settingsOpen,
            page,
            downloads,
            opened
        ->
        assertTrue(
            ScreenStack.onStack(
                destinations,
                settingsOpen,
                page,
                downloads,
                opened
            ).containsAll(destinations)
        )
    }

    // Fixes the kind (table): Library folder of the previous TIDAL account open for the next one
    @Test fun aMainScreenThatNeedsTheAccountLeavesTheStackWithIt() = everyCombination {
            _,
            settingsOpen,
            page,
            downloads,
            opened
        ->
        // Without an account the app offers the screen of the device alone.
        val offered = listOf("device")
        val onStack = ScreenStack.onStack(offered, settingsOpen, page, downloads, opened)
        assertEquals(offered, onStack.filter { it in destinations })
    }

    @Test fun whatIsShownFollowsTheOrderOfTheScreens() {
        fun top(settings: Boolean, page: SettingsPage?, downloads: Boolean, opened: OpenPages) =
            ScreenStack.top("home", settings, page, downloads, opened)
        val pages = opened("local:1", "artist/1")
        assertEquals("downloads", top(true, null, true, pages))
        assertEquals("settings", top(true, null, false, pages))
        assertEquals("settings.Repeats", top(true, SettingsPage.Repeats, false, pages))
        assertEquals("page:1:artist/1", top(false, null, false, pages))
        assertEquals(
            "page:1:release:local:1",
            top(false, null, false, opened("artist/1", "local:1"))
        )
        assertEquals("home", top(false, null, false, opened()))
    }

    @Test fun aPageStaysOnTheStackWhileSettingsIsOpenOverIt() {
        val pages = opened("artist/123")
        val onStack = ScreenStack.onStack(destinations, true, null, false, pages)
        assertTrue(ScreenStack.page(pages.entries.single()) in onStack)
        assertEquals("settings", ScreenStack.top("home", true, null, false, pages))
    }

    @Test fun settingsLeavesTheStackWhenItIsClosed() = everyCombination {
            _,
            _,
            page,
            downloads,
            opened
        ->
        val onStack = ScreenStack.onStack(destinations, false, page, downloads, opened)
        assertFalse(
            "Settings is closed, but ${onStack.filter { it.startsWith("settings") }} is kept",
            onStack.any { it.startsWith("settings") }
        )
    }

    @Test fun theSamePageTwiceOnTheStackHasTwoPlaces() {
        for ((first, second) in listOf("artist/1" to "album/2", "local:1" to "artist/1")) {
            val pages = opened(first, second, first)
            val onStack = ScreenStack.onStack(destinations, false, null, false, pages)
            assertEquals("$onStack", destinations.size + 3, onStack.size)
        }
    }

    @Test fun aLicenceDocumentKeepsTheLicenceListAndSettingsBelowIt() {
        val onStack =
            ScreenStack.onStack(destinations, true, SettingsPage.Apache, false, opened())
        assertTrue(ScreenStack.settingsPage(SettingsPage.Apache) in onStack)
        assertTrue(ScreenStack.settingsPage(SettingsPage.Licenses) in onStack)
        assertTrue("settings" in onStack)
    }

    @Test fun aClosedPageLeavesTheStack() {
        val pages = opened("artist/1", "album/2")
        assertFalse(
            ScreenStack.page(pages.entries.last()) in
                ScreenStack.onStack(destinations, false, null, false, pages.back())
        )
    }

    /** A page is kept under its name, so what the listener left on it is there as before. */
    @Test fun aPageKeepsItsNameWhenThePlaylistBelowItIsDeleted() {
        val pages = opened("artist/1", "local:1", "album/2")
        fun top(pages: OpenPages) = ScreenStack.top("home", false, null, false, pages)
        assertEquals(top(pages), top(pages.without("local:1")))
    }

    @Test fun theDownloadQueueAndADetailPageStayWhileTheyAreOpen() {
        val pages = opened("local:1")
        val onStack = ScreenStack.onStack(destinations, false, null, true, pages)
        assertTrue("downloads" in onStack)
        assertTrue(ScreenStack.page(pages.entries.single()) in onStack)
        assertFalse(
            "downloads" in ScreenStack.onStack(destinations, false, null, false, pages)
        )
    }
}
