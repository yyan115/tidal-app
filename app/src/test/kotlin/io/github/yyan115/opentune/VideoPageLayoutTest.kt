package io.github.yyan115.opentune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.VideoActions
import io.github.yyan115.opentune.ui.VideoLook
import io.github.yyan115.opentune.ui.VideoPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Nothing on the page of a music video lies over something else that the listener reads. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h960dp-mdpi")
class VideoPageLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private data class Phone(val width: Int, val height: Int, val text: Float)

    // The first two are a phone of 320 dp by 568 dp without the room that the bars of Android take.
    private val phones =
        listOf(320 to 520, 568 to 272, 360 to 640, 640 to 360, 411 to 891, 891 to 411)
            .flatMap { size -> listOf(1f, 1.3f, 2f).map { Phone(size.first, size.second, it) } }
    private var phone by mutableStateOf(phones[0])
    private var look by mutableStateOf(VideoLook("A video"))

    private fun show() = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f, phone.text)) {
            Box(Modifier.requiredSize(phone.width.dp, phone.height.dp)) {
                VideoPage(look, VideoActions(), controls = true) {}
            }
        }
    }

    private fun places(what: SemanticsMatcher): List<Rect> {
        compose.waitForIdle()
        return compose.onAllNodes(what).fetchSemanticsNodes().map { it.boundsInRoot }
    }

    private val reason = app.getString(R.string.page_error_unreachable)

    /** The page in each of its states. A video that failed can have played before. */
    private val looks = mapOf(
        "loading" to VideoLook("A video", loading = true),
        "loading again" to
            VideoLook("A video", loading = true, position = 61_000, duration = 215_000),
        "failed" to VideoLook("A video", error = reason),
        "failed later" to
            VideoLook("A video", error = reason, position = 61_000, duration = 215_000),
        "paused" to VideoLook("A video", position = 61_000, duration = 215_000),
        "playing" to VideoLook("A video", playing = true, position = 61_000, duration = 215_000)
    )

    // Fixes: Error message of a music video hidden behind the play button
    // Fixes the kind (table): Error message of a music video hidden behind the play button
    // Fixes: Loading indicator of a music video hidden behind the play button
    // Fixes: Error message of a music video over its title on a small phone on its side
    // Fixes the kind (table): Error message of a music video over its title on a small phone on its side
    // Fixes the kind (table): Loading indicator of a music video hidden behind the play button
    @Test fun nothingLiesOverAnotherPartOfThePageInAnyState() {
        val parts = mapOf(
            "title" to hasText("A video"),
            "play button" to hasContentDescription(app.getString(R.string.video_play)),
            "pause button" to hasContentDescription(app.getString(R.string.video_pause)),
            "reason" to hasText(reason),
            "loading indicator" to
                SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
                    .and(SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress)),
            "position" to SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        )
        val middle = setOf("play button", "pause button", "reason", "loading indicator")
        val seen = mutableSetOf<String>()
        show()
        for ((name, state) in looks) {
            look = state
            for (one in phones) {
                phone = one
                val found = parts.mapValues { places(it.value) }.filterValues { it.isNotEmpty() }
                seen += found.keys
                assertTrue(
                    "$name on $one shows nothing in the middle",
                    found.keys.any(middle::contains)
                )
                val all = found.flatMap { (part, rects) -> rects.map { part to it } }
                for ((number, first) in all.withIndex()) {
                    for (second in all.drop(number + 1)) {
                        val both = "$name on $one: ${first.first} and ${second.first}"
                        assertFalse(both, first.second.overlaps(second.second))
                    }
                }
            }
        }
        assertEquals("The parts that were seen", parts.keys, seen)
    }
}
