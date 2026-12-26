package io.github.yyan115.opentune

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.yyan115.opentune.ShownPage.Seen
import io.github.yyan115.opentune.ShownPage.Window
import io.github.yyan115.opentune.ShownPage.Words
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.Destination
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.ReleasePage
import io.github.yyan115.opentune.ui.SettingsPage

/**
 * Reads the page that the app shows from the semantics of its windows, for a test that does not
 * drive the app itself. The rule of the Compose tests takes the clock of the app over and waits
 * until nothing moves, which would hold back an app that the Monkey touches. This reader only looks
 * at the windows that are there. It runs on the main thread.
 */
class ShownWindows(context: Context) {
    private val words = Words(
        titles = buildMap {
            Destination.entries.forEach { put(context.getString(it.title), it.pageName()) }
            put(context.getString(R.string.nav_settings), "Settings")
            put(context.getString(R.string.downloads_queue_title), "Download queue")
            SettingsPage.entries.forEach {
                put(context.getString(it.title), "Settings: ${it.name}")
            }
        },
        // The menu of a song has a row with the title of the sheet that it opens, so it is first.
        sheets = listOf(
            context.getString(R.string.track_play_next) to "Song menu",
            context.getString(R.string.playlist_add) to "Add to playlist",
            context.getString(R.string.eq_title) to "Equalizer",
            context.getString(R.string.sleep_title) to "Sleep timer",
            context.getString(R.string.source_title) to "Song details"
        )
    )

    private fun Destination.pageName() = if (this == Destination.Device) "On device" else name

    /** The name of the page, for the activity whose window is [main] and the [state] of the app. */
    fun page(main: View, state: AppState): String {
        var title: String? = null
        var playerOpen = false
        val windows = WindowInspector.getGlobalWindowViews().filter { it.isShown }.map { window ->
            val tags = HashSet<String>()
            val texts = HashSet<String>()
            nodes(window).forEach { node ->
                val tag = node.config.getOrNull(SemanticsProperties.TestTag)
                val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") {
                    it.text
                }
                if (tag == "page-title") title = text
                if (tag == "player-container") playerOpen = fills(node, window)
                tag?.let(tags::add)
                text?.let(texts::add)
            }
            Window(window === main, tags, texts)
        }
        val top = state.opened.top
        val route = (top as? PageRoute)?.path
        val detail = (top as? ReleasePage)?.release?.type?.name
        return ShownPage.name(Seen(windows, title, route, detail, playerOpen), words)
    }

    /** Whether the player has come to the top of its window, which it slides into from below. */
    private fun fills(player: SemanticsNode, window: View): Boolean =
        player.layoutInfo.coordinates.positionInWindow().y < window.height * OPEN_SHARE

    private fun nodes(view: View): List<SemanticsNode> = buildList {
        fun walk(node: SemanticsNode) {
            if (node.layoutInfo.isPlaced) add(node)
            node.children.forEach(::walk)
        }
        fun look(part: View) {
            if (part is RootForTest) walk(part.semanticsOwner.unmergedRootSemanticsNode)
            if (part is ViewGroup) (0 until part.childCount).forEach { look(part.getChildAt(it)) }
        }
        look(view)
    }

    private companion object {
        /** The player counts as open when at most this share of the screen shows above it. */
        const val OPEN_SHARE = 0.1f
    }
}
