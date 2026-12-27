package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LinkPage
import io.github.yyan115.opentune.ui.Windows
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The page of a link waits while the listener is working on something over the pages. Every order
 * of a window, a tap on a link, typing and the answer is held here.
 */
@RunWith(RobolectricTestRunner::class)
class LinkPageTest {
    private val ui = MutableStateFlow(AppState())
    private val windows = Windows()
    private val opened = mutableListOf<String>()
    private val link = LinkPage(ui) { opened += it.id }
    private val album = Release("5", "Album", "", type = ReleaseType.ALBUM)
    private val other = Release("6", "Another album", "", type = ReleaseType.ALBUM)

    /** The windows that are closed for the page, as the screen then takes them away. */
    private val closed = mutableListOf<Windows.Window>()

    private fun open(kind: Windows.Kind): Windows.Window {
        lateinit var window: Windows.Window
        window = windows.window(kind) {
            closed += window
            windows.leave(window)
        }
        windows.show(window)
        return window
    }

    private enum class Typed { Never, BeforeTheTap, AfterTheTap }

    @Test fun aPageWaitsWhileSomethingWasTypedOrAQuestionWasOpenedSinceTheTap() {
        for (kind in Windows.Kind.entries) {
            for (after in listOf(false, true)) {
                // A window that opens after the tap cannot be typed in before it.
                for (typed in Typed.entries.filterNot { after && it == Typed.BeforeTheTap }) {
                    holds(kind, after, typed)
                }
            }
        }
    }

    private fun holds(kind: Windows.Kind, after: Boolean, typed: Typed) {
        val moment = "$kind, opened after the tap: $after, typed: $typed"
        opened.clear()
        closed.clear()
        val before = if (after) null else open(kind)
        if (typed == Typed.BeforeTheTap) before!!.typed = true
        link.tapped(windows)
        val window = before ?: open(kind)
        if (typed == Typed.AfterTheTap) window.typed = true
        link.arrive(album)
        val waits = typed != Typed.Never || (kind == Windows.Kind.Question && after)
        assertEquals(moment, if (waits) emptyList() else listOf("5"), opened)
        assertEquals(moment, waits, ui.value.waitingLink != null)
        assertEquals(moment, if (waits) emptyList() else listOf(window), closed)
        link.openWaiting()
        assertEquals("$moment: while it is open", if (waits) 0 else 1, opened.size)
        windows.leave(window)
        link.openWaiting()
        assertEquals("$moment: once it is closed", listOf("5"), opened)
        assertEquals(moment, null, ui.value.waitingLink)
    }

    /** A song without an album only plays, so nothing opens when the window closes later. */
    @Test fun aLinkWithoutAPageDoesNotWait() {
        link.tapped(windows)
        val window = open(Windows.Kind.Question)
        link.arrive(null)
        assertEquals(null, ui.value.waitingLink)
        assertEquals(emptyList<Windows.Window>(), closed)
        assertEquals(false, ui.value.linkArrived)
        windows.leave(window)
    }

    /** A tap on a notification asks for something else, later than the link that waits. */
    @Test fun aTapOnANotificationForgetsTheLinkThatWaits() {
        link.tapped(windows)
        val window = open(Windows.Kind.Question)
        link.arrive(album)
        link.drop()
        windows.leave(window)
        link.openWaiting()
        assertEquals(emptyList<String>(), opened)
    }

    /** What a later link names may not be there, and then the page that waits is still wanted. */
    @Test fun aLaterLinkThatLeadsNowhereKeepsTheLinkThatWaits() {
        link.tapped(windows)
        val window = open(Windows.Kind.Question)
        link.arrive(album)
        link.tapped(windows)
        link.openWaiting()
        assertEquals("While the later link loads", emptyList<String>(), opened)
        windows.leave(window)
        link.openWaiting()
        assertEquals(listOf("5"), opened)
    }

    /** The question was open before the later tap, so it does not hold the later link. */
    @Test fun aLaterLinkThatLeadsSomewhereTakesThePlaceOfTheOneThatWaits() {
        link.tapped(windows)
        val window = open(Windows.Kind.Question)
        link.arrive(album)
        link.tapped(windows)
        link.arrive(other)
        assertEquals(listOf("6"), opened)
        assertEquals(listOf(window), closed)
        assertEquals(null, ui.value.waitingLink)
    }

    @Test fun aLaterLinkWaitsInThePlaceOfTheOneBeforeWhileSomethingIsTyped() {
        val window = open(Windows.Kind.Sheet)
        window.typed = true
        link.tapped(windows)
        link.arrive(album)
        link.tapped(windows)
        link.arrive(other)
        assertEquals(emptyList<String>(), opened)
        windows.leave(window)
        link.openWaiting()
        assertEquals(listOf("6"), opened)
    }
}
