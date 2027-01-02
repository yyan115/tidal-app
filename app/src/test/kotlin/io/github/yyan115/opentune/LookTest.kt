package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppDialog
import io.github.yyan115.opentune.ui.AppFonts
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DialogConfirm
import io.github.yyan115.opentune.ui.ErrorCard
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.NowPlayingScreen
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PlaybackState
import io.github.yyan115.opentune.ui.PlayerSheet
import io.github.yyan115.opentune.ui.SectionTitle
import io.github.yyan115.opentune.ui.SleepTimerSheet
import io.github.yyan115.opentune.ui.StatisticsContent
import io.github.yyan115.opentune.ui.TrackListActions
import io.github.yyan115.opentune.ui.WelcomeScreen
import io.github.yyan115.opentune.ui.appThemes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is cut, uneven or hard to reach on a small or low screen, measured. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h568dp-xhdpi")
class LookTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private fun themed(content: @Composable () -> Unit) = compose.setContent {
        val density = Density(LocalDensity.current.density, textScale)
        CompositionLocalProvider(LocalDensity provides density) {
            OpenTuneTheme("dark") { content() }
        }
    }

    private var textScale by mutableFloatStateOf(1f)

    /** The largest size of text that Android offers, for what is drawn after this call. */
    private fun largestText() {
        textScale = 2f
    }

    private fun text(words: String) = compose.onNodeWithText(words, useUnmergedTree = true)

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val found = mutableListOf<TextLayoutResult>()
        val node = fetchSemanticsNode()
        val _ = node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(found)
        return found.single()
    }

    private fun SemanticsNodeInteraction.bounds() = fetchSemanticsNode().boundsInRoot

    // Fixes: Choices of dialogs and the sleep timer out of reach on a low screen
    @Config(qualifiers = "w640dp-h320dp-land-xhdpi")
    @Test
    fun theLastChoiceOfALongDialogCanBeReached() {
        themed {
            AppDialog(
                onDismissRequest = {},
                title = { Text("Title") },
                text = {
                    Column { repeat(12) { Text("Choice $it", Modifier.height(48.dp)) } }
                },
                confirmButton = { DialogConfirm({}) { Text("Done") } }
            )
        }
        compose.onNodeWithText("Choice 11").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsDisplayed()
    }

    // Fixes: Choices of dialogs and the sleep timer out of reach on a low screen
    @Config(qualifiers = "w640dp-h320dp-land-xhdpi")
    @Test
    fun theSleepTimerCanBeTurnedOffWithThePhoneOnItsSide() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        themed { SleepTimerSheet(AppState(sleepAtTrackEnd = true), model) {} }
        compose.onNodeWithText(app.getString(R.string.sleep_turn_off)).performScrollTo()
            .assertIsDisplayed()
    }

    // Fixes: Buttons and centred lines that do not line up with large text
    @Test fun everyPeriodOfTheStatisticsIsAsHighAsTheOthers() {
        largestText()
        themed { StatisticsContent(null, 30) {} }
        val labels = listOf(
            app.countText(R.plurals.stats_days, 7, 7),
            app.countText(R.plurals.stats_days, 30, 30),
            app.getString(R.string.stats_year),
            app.getString(R.string.stats_all)
        )
        val heights = labels.map { compose.onNodeWithText(it).bounds().height }
        assertEquals(List(labels.size) { heights.max() }, heights)
    }

    // Fixes: Buttons and centred lines that do not line up with large text
    @Test fun aCentredTextKeepsEveryLineInTheMiddle() {
        largestText()
        themed { WelcomeScreen({}, {}) }
        val layout = text(app.getString(R.string.welcome_local)).layout()
        val middle = layout.size.width / 2f
        repeat(layout.lineCount) {
            assertEquals(middle, (layout.getLineLeft(it) + layout.getLineRight(it)) / 2, 2f)
        }
    }

    // Fixes: Words cut or broken on small phones and with large text
    @Test fun aSectionTitleNeverBreaksAWord() {
        largestText()
        themed { SectionTitle("Playlists", "New playlist") }
        val layout = text("Playlists").layout()
        assertEquals(1, layout.lineCount)
        assertNull(howCut(layout))
    }

    @Test fun aSectionTitleStaysAtTheStartOfAMirroredScreen() {
        themed {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalContentColor provides Color.White
            ) {
                Box(Modifier.background(Color.Black)) { SectionTitle("Queue", "Clear") }
            }
        }
        val picture = text("Queue").captureToImage().toPixelMap()
        fun ink(columns: IntRange) = columns.any { x ->
            (0 until picture.height).any { y -> picture[x, y].red > 0.5f }
        }
        assertTrue("At the right", ink(picture.width / 2 until picture.width))
        assertFalse("Not at the left", ink(0 until picture.width / 2))
    }

    // Fixes: Numbers and full stops at the wrong end of a line on right-to-left phones
    // Fixes the kind (table): Numbers and full stops at the wrong end of a line on right-to-left phones
    @Test fun numbersAndFullStopsStayInPlaceOnAMirroredScreen() {
        val line = "30 tracks left."
        // The layout that is drawn is asked. The one for a screen reader knows no direction.
        val drawn = mutableMapOf<Int, TextLayoutResult>()
        var styles = 0
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                OpenTuneTheme("dark") {
                    val all = everyStyle()
                    styles = all.size
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        all.forEachIndexed { at, style ->
                            Text(
                                line,
                                Modifier.fillMaxWidth(),
                                style = style,
                                onTextLayout = { drawn[at] = it }
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(styles, drawn.size)
        for ((at, layout) in drawn) {
            val number = layout.getBoundingBox(0)
            val stop = layout.getBoundingBox(line.lastIndex)
            assertTrue("The number comes first in style $at", number.right <= stop.left)
            val width = layout.size.width.toFloat()
            assertEquals("At the start side in style $at", width, layout.getLineRight(0), 1f)
        }
    }

    @Composable private fun everyStyle() = with(MaterialTheme.typography) {
        listOf(
            displayLarge, displayMedium, displaySmall, headlineLarge, headlineMedium,
            headlineSmall, titleLarge, titleMedium, titleSmall, bodyLarge, bodyMedium, bodySmall,
            labelLarge, labelMedium, labelSmall, AppFonts.title(27, 32)
        )
    }

    // Fixes: Numbers and full stops at the wrong end of a line on right-to-left phones
    @Test fun theFormatInThePlayerIsReadAsOneLineOnAMirroredScreen() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val state = AppState(
            playback = PlaybackState(
                queue = listOf(Track("1", "A song", "Artist")),
                index = 0,
                quality = "FLAC · 16-bit · 44.1 kHz"
            )
        )
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                OpenTuneTheme("dark") {
                    val scope = rememberCoroutineScope()
                    val sheet = remember { PlayerSheet(true, scope) }
                    NowPlayingScreen(state, model, sheet, {}, {}, {}, {})
                }
            }
        }
        val resolution = listOf(R.string.unit_bits to "16", R.string.unit_khz to "44.1")
            .joinToString(" · ") { (unit, number) -> app.getString(unit, number) }
        val codec = text("FLAC").bounds()
        val rest = text("  /  $resolution").bounds()
        assertTrue("The codec stands before the rest", codec.right <= rest.left + 0.5f)
    }

    @Test fun thePeriodsKeepTheirHeightAtTheUsualTextSize() {
        themed { StatisticsContent(null, 30) {} }
        val height = compose.onNodeWithText(app.getString(R.string.stats_all)).bounds().height
        assertEquals(with(compose.density) { 40.dp.toPx() }, height, 0.5f)
    }

    // Fixes: Words cut or broken on small phones and with large text
    @Test fun noPeriodOfTheStatisticsIsCutInAnyTheme() {
        var theme by mutableStateOf(appThemes.first().id)
        compose.setContent {
            val density = Density(LocalDensity.current.density, 2f)
            CompositionLocalProvider(LocalDensity provides density) {
                OpenTuneTheme(theme) { StatisticsContent(null, 30) {} }
            }
        }
        val labels = listOf(
            app.countText(R.plurals.stats_days, 7, 7),
            app.countText(R.plurals.stats_days, 30, 30),
            app.getString(R.string.stats_year),
            app.getString(R.string.stats_all)
        )
        val cut = appThemes.flatMap { each ->
            theme = each.id
            compose.waitForIdle()
            labels.mapNotNull { label ->
                howCut(text(label).layout())?.let { "${each.id}: $label $it" }
            }
        }
        assertEquals(emptyList<String>(), cut)
    }

    // Fixes: Words cut or broken on small phones and with large text
    // The player is a window of its own, which takes the size of text from the phone.
    @Config(fontScale = 2f)
    @Test
    fun theLabelOfADownloadedSongShowsInFullBelowThePlayer() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val song = Track("1", "A song", "Artist")
        val state = AppState(
            playback = PlaybackState(queue = listOf(song), index = 0),
            local = listOf(song)
        )
        compose.setContent {
            OpenTuneTheme("dark") {
                val scope = rememberCoroutineScope()
                val sheet = remember { PlayerSheet(true, scope) }
                NowPlayingScreen(state, model, sheet, {}, {}, {}, {})
            }
        }
        assertNull(howCut(text(app.getString(R.string.player_downloaded)).layout()))
    }

    // Fixes: Buttons and centred lines that do not line up with large text
    @Test fun everyButtonBesidePlayIsAsHighAsPlay() {
        largestText()
        // As in a list, which gives its rows no height to fill.
        themed {
            Column(Modifier.verticalScroll(rememberScrollState())) { TrackListActions({}, {}) }
        }
        assertEquals(
            compose.onNodeWithTag("play-all").bounds().height,
            compose.onNodeWithTag("shuffle-all").bounds().height,
            0.5f
        )
    }

    // Fixes: Buttons and centred lines that do not line up with large text
    @Test fun theRetryOfAnErrorStartsOnTheLineOfItsMessage() {
        themed { ErrorCard("No connection", {}) }
        assertEquals(
            text("No connection").bounds().left,
            text(app.getString(R.string.action_retry)).bounds().left,
            0.5f
        )
    }

    // Fixes the kind (rule): Choices of dialogs and the sleep timer out of reach on a low screen
    @Test fun everySheetAndDialogScrollsWhatItHolds() {
        val sheets = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .flatMap { file ->
                val text = file.readText()
                Regex("""\n\s+AppSheet\(""").findAll(text).map { call ->
                    file.name to block(text, call.range.last)
                }
            }
        val still = sheets.filterNot { (_, holds) ->
            "verticalScroll(" in holds || "LazyColumn(" in holds
        }
        assertEquals(emptyList<String>(), still.map { it.first }.toList())
        val dialog = File("src/main/kotlin/io/github/yyan115/opentune/ui/AppDialog.kt")
        assertTrue("A dialog scrolls", "verticalScroll(" in dialog.readText())
    }

    /** What the braces hold that follow the call whose bracket opens at [from]. */
    private fun block(text: String, from: Int): String {
        var at = from
        var depth = 0
        do {
            if (text[at] == '(') depth++
            if (text[at] == ')') depth--
            at++
        } while (depth > 0)
        val start = text.indexOf('{', at - 1)
        at = start
        do {
            if (text[at] == '{') depth++
            if (text[at] == '}') depth--
            at++
        } while (depth > 0)
        return text.substring(start, at)
    }

    // Fixes the kind (table): Buttons and centred lines that do not line up with large text
    @Test fun whatStandsSideBySideIsAsHighAtEverySizeOfText() {
        themed {
            Column {
                TrackListActions({}, {})
                StatisticsContent(null, 30) {}
            }
        }
        val stats = listOf(app.getString(R.string.stats_year), app.getString(R.string.stats_all))
        for (scale in listOf(1f, 1.3f, 2f)) {
            textScale = scale
            compose.waitForIdle()
            val play = compose.onNodeWithTag("play-all").bounds().height
            val shuffle = compose.onNodeWithTag("shuffle-all").bounds().height
            assertEquals("Play and Shuffle at $scale", play, shuffle, 0.5f)
            val month = app.countText(R.plurals.stats_days, 30, 30)
            val periods = (stats + month).map { compose.onNodeWithText(it).bounds().height }
            assertEquals("The periods at $scale", List(periods.size) { periods.max() }, periods)
        }
    }
}
