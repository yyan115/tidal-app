package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every word of the app shows in full on the smallest phone with the largest text: no name of a
 * button, title or note ends in dots, is cut at an edge or breaks inside a word. Names of songs and
 * lists come from the outside and may be cut.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h568dp-xhdpi")
class LabelsInFullTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val labels by lazy {
        val fixed = R.string::class.java.fields.map { app.getString(it.getInt(null)) }
            .filter { '%' !in it }
        // The periods of the statistics are plurals.
        val periods = listOf(7, 30).map { app.countText(R.plurals.stats_days, it, it) }
        (fixed + periods).toSet()
    }

    private fun cut(node: SemanticsNode): List<String> {
        val words = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        if (words.none { it in labels }) return emptyList()
        val how = layoutsOf(node).firstNotNullOfOrNull(::howCut) ?: return emptyList()
        return words.filter { it in labels }.map { "$it, $how" }
    }

    // Fixes: Words cut or broken on small phones and with large text
    // Fixes the kind (table): Words cut or broken on small phones and with large text
    @Test fun noWordOfTheAppIsCutWithTheLargestTextOnTheSmallestPhone() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val shown = mutableStateOf<Pair<ScreenCase, Int>?>(null)
        val size = ScreenMatrix.sizes.first()
        val row = ScreenMatrix.Row("dark", 2.0f, size, LayoutDirection.Ltr)
        compose.setContent {
            shown.value?.let { (case, tick) -> key(tick) { ScreenMatrix.Frame(case, row, model) } }
        }
        val found = sortedSetOf<String>()
        ScreenCatalog.cases().forEachIndexed { tick, case ->
            shown.value = null
            compose.waitForIdle()
            shown.value = case to tick
            compose.waitForIdle()
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), true)
                .fetchSemanticsNodes()
                .flatMap(::cut)
                .forEach { found += "${case.screen} (${case.state}): $it" }
        }
        assertEquals("", found.joinToString("\n"))
    }
}
