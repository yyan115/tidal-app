package io.github.yyan115.opentune

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.AvoidRepeatsContent
import io.github.yyan115.opentune.ui.MainViewModel.ExcludedTrack
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The fields of a custom time and the line of their error are above the keyboard of a small phone.
 *
 * The keyboard goes and comes back when the next field takes the focus, and nothing promises the
 * page a look at it in between. The test gives the page each height of the keyboard and lays it out
 * at once, and the page looks only where the test waits for it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xhdpi")
class CustomTimeAboveKeyboardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A page that was just opened, with a text of the size [scale] and [songs] songs avoided. */
    private class Page(val scale: Float, val songs: Int)

    private val fields = listOf("repeats-days", "repeats-hours", "repeats-minutes")
    private val messages = listOf(
        R.string.repeats_error_empty,
        R.string.repeats_error_zero,
        R.string.repeats_error_large
    )
    private val page = mutableStateOf(Page(1f, 0))
    private val minutes = mutableStateOf(CUSTOM)
    private val room = mutableStateOf(1f)
    private var keyboard = 0

    @Before fun showThePage() {
        compose.setContent {
            val shown = page.value
            val density = Density(LocalDensity.current.density, shown.scale)
            CompositionLocalProvider(LocalDensity provides density) {
                key(shown) {
                    OpenTuneTheme("dark") {
                        Box(Modifier.fillMaxHeight(room.value).padding(top = BARS)) {
                            AvoidRepeatsContent(
                                AppState(settings = Settings(avoidRepeatMinutes = minutes.value)),
                                List(shown.songs) { ExcludedTrack(Fixtures.track(it), NOW) },
                                NOW,
                                { minutes.value = it },
                                {}
                            )
                        }
                    }
                }
            }
        }
    }

    private fun open(scale: Float, songs: Int) {
        keyboard(0)
        minutes.value = CUSTOM
        page.value = Page(scale, songs)
        compose.waitForIdle()
    }

    /**
     * Gives the page a keyboard of [height] pixels and lays the page out, all at once. The page has
     * no moment to look at the new height before the next call.
     */
    private fun keyboard(height: Int) {
        val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
            .setVisible(WindowInsetsCompat.Type.ime(), height > 0)
            .build()
        compose.runOnUiThread {
            val _ = ViewCompat.dispatchApplyWindowInsets(content.getChildAt(0), insets)
            root.measureAndLayoutForTest()
        }
        keyboard = height
    }

    private val root: RootForTest by lazy {
        checkNotNull(compose.onRoot().fetchSemanticsNode().root)
    }

    private fun type(field: Int, text: String) =
        compose.onNodeWithTag(fields[field]).performTextReplacement(text)

    private fun nodes(matcher: SemanticsMatcher): List<SemanticsNode> =
        compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()

    private fun message() = messages.map(compose.activity::getString)
        .flatMap { nodes(hasText(it)) }.singleOrNull()

    /** Where the node ends, also when a part of it is behind the edge of the list. */
    private fun SemanticsNode.end() = positionInRoot.y + size.height

    /**
     * The parts of the entry that are not whole between the top of the list and the keyboard. An
     * entry that is too tall for that space has the field with the focus there.
     */
    private fun hidden(): List<String> {
        compose.waitForIdle()
        val list = nodes(hasTestTag("repeats-list")).single()
        val top = list.positionInRoot.y
        val end = compose.onRoot().fetchSemanticsNode().size.height - keyboard
        assertEquals("The list ends at the keyboard", end.toFloat(), list.end(), 1f)
        val parts = fields.map { it to nodes(hasTestTag(it)).single() } +
            listOfNotNull(message()?.let { "message" to it })
        val height = parts.maxOf { it.second.end() } - parts.minOf { it.second.positionInRoot.y }
        return parts.filter { (_, node) ->
            height <= end - top || node.config.getOrNull(SemanticsProperties.Focused) == true
        }.filter { (_, node) -> node.positionInRoot.y < top - 1 || node.end() > end + 1 }
            .map { (name, node) ->
                "$name at ${node.positionInRoot.y} to ${node.end()} of $top to $end, entry $height"
            }
    }

    /** Types [texts] into the fields, into the field [last] at last, so that it has the focus. */
    private fun type(texts: List<String>, last: Int) {
        val order = fields.indices - last + last
        order.forEach { type(it, texts[it]) }
    }

    @Test fun theLineOfTheErrorIsAboveAKeyboardThatWentAndCameBackBeforeThePageLooked() {
        open(scale = 1f, songs = 0)
        type(listOf("", "", ""), last = 2)
        keyboard(KEYBOARD)
        assertTrue("The error shows", message() != null)
        assertEquals("While the keyboard stands still", emptyList<String>(), hidden())
        keyboard(0)
        keyboard(KEYBOARD)
        assertEquals("After it went and came back", emptyList<String>(), hidden())
    }

    @Test fun theWholeEntryIsAboveTheKeyboardAfterEveryWayOfTheKeyboardBetweenTwoLooks() {
        // The heights at the first look, between the looks and at the second look.
        val ways = listOf(
            listOf(KEYBOARD, 0, KEYBOARD),
            listOf(KEYBOARD, 0, KEYBOARD + 100),
            listOf(KEYBOARD, KEYBOARD + 100, KEYBOARD),
            listOf(KEYBOARD - 100, 0, KEYBOARD)
        )
        // No error, and each of the three errors.
        val times = listOf(
            listOf("2", "0", "0"),
            listOf("", "", ""),
            listOf("0", "0", "0"),
            listOf("366", "0", "0")
        )
        val found = mutableListOf<String>()
        for (scale in listOf(1f, 1.5f, 2f)) {
            for (songs in listOf(0, 20)) {
                times.forEachIndexed { number, time ->
                    ways.forEach { way ->
                        open(scale, songs)
                        type(time, last = number % fields.size)
                        keyboard(way.first())
                        val before = hidden().map { "first look, $it" }
                        way.drop(1).forEach(::keyboard)
                        val after = hidden().map { "second look, $it" }
                        val case = "Text $scale, $songs songs, $time, $way"
                        found += (before + after).map { "$case: $it" }
                    }
                }
            }
        }
        assertEquals("Hidden parts", "", found.joinToString("\n"))
    }

    /** Where the songs on the screen stand. */
    private fun songs(): Map<String, Float> {
        val titles = nodes(hasText("Song number", substring = true))
        return titles.associate {
            it.config[SemanticsProperties.Text].first().text to it.positionInRoot.y
        }
    }

    // Fixes: Avoid repeats list jumping back when the keyboard closes
    // Fixes the kind (table): Avoid repeats list jumping back when the keyboard closes
    @Test fun aListThatTheListenerMovedStaysThereHoweverTheKeyboardCloses() {
        // The keyboard is gone at once, or it slides out and the page sees it on its way.
        val ways = listOf(listOf(0), listOf(KEYBOARD / 2, 0))
        for (scale in listOf(1f, 1.5f, 2f)) {
            for (way in ways) {
                open(scale, songs = 20)
                type(0, "2")
                keyboard(KEYBOARD)
                compose.waitForIdle()
                val list = compose.onNodeWithTag("repeats-list")
                list.performTouchInput { swipeUp(durationMillis = 2_000) }
                compose.waitForIdle()
                val places = songs()
                assertTrue("The songs are on the screen", places.isNotEmpty())
                way.forEach(::keyboard)
                compose.waitForIdle()
                val after = songs().filterKeys { it in places }
                assertEquals("The places of the songs, text $scale, $way", places, after)
            }
        }
    }

    @Test fun nothingScrollsWhenTheListGetsShorterWithoutAKeyboard() {
        open(scale = 1f, songs = 0)
        fun place() = nodes(hasText(compose.activity.getString(R.string.settings_off)))
            .single().positionInRoot.y
        val before = place()
        // Half of the height is what a split screen leaves.
        room.value = .5f
        assertEquals("The first option", before, place(), 0f)
    }

    private companion object {
        /** Two days, which is none of the presets, so the page opens with the custom entry. */
        const val CUSTOM = 2 * 1440
        const val NOW = 1_700_000_000_000L

        /** The height that the keyboard of Android has on a phone of this size, in pixels. */
        const val KEYBOARD = 470

        /** The height of the status bar, the top bar and the title of the page. */
        val BARS = 120.dp
    }
}
