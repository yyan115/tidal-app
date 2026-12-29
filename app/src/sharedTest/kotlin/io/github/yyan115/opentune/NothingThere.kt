package io.github.yyan115.opentune

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry

/**
 * The texts that say that a page, a list or a sheet has nothing, and the counts of nothing. A
 * screen shows one of them only when it knows that it is true: not while its content loads, and not
 * after the content did not come.
 */
object NothingThere {
    val texts = listOf(
        R.string.library_no_saved,
        R.string.library_no_albums,
        R.string.library_no_artists,
        R.string.playlist_none,
        R.string.folder_empty,
        R.string.mixes_none,
        R.string.detail_no_tracks,
        R.string.search_none,
        R.string.search_no_tracks,
        R.string.search_no_results,
        R.string.credits_none,
        R.string.page_empty_title,
        R.string.repeats_none,
        R.string.stats_empty,
        R.string.home_empty_title,
        R.string.device_empty_title,
        R.string.downloads_queue_empty,
        R.string.playlist_add_empty,
        R.string.folder_none_hint,
        R.string.source_added_by_hand,
        R.string.device_filter_empty,
        R.string.queue_empty_title,
        R.string.lyrics_none,
        R.string.eq_unavailable
    )
    val counts = listOf(R.plurals.track_count, R.plurals.stats_listens)

    /** What the screen in the state of [case] says without knowing it, in [tree]. */
    fun problems(
        compose: ComposeTestRule,
        case: ScreenCase,
        tree: List<SemanticsNode> = LayoutRules.tree(compose)
    ): List<String> {
        if (case.known) return emptyList()
        val resources =
            InstrumentationRegistry.getInstrumentation().targetContext.resources
        val nothing = texts.map { resources.getString(it) } +
            counts.map { resources.getQuantityString(it, 0, 0) }
        return tree.flatMap { Readability.texts(it) }
            .mapNotNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            }
            .filter { it in nothing }.distinct()
            .map { "says that nothing is there before it is known: \"$it\"" }
    }
}
