package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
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
import org.robolectric.annotation.GraphicsMode

/** Every control of every screen that a finger moves has a name for a screen reader. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ControlNamesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Fixes the kind (table): Sliders without a name for a screen reader
    @Test fun everyControlThatMovesHasAName() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val shown = mutableStateOf<Pair<ScreenCase, Int>?>(null)
        val size = ScreenMatrix.sizes[1]
        val row = ScreenMatrix.Row("dark", 1.0f, size, LayoutDirection.Ltr)
        compose.setContent {
            shown.value?.let { (case, tick) -> key(tick) { ScreenMatrix.Frame(case, row, model) } }
        }
        val unnamed = sortedSetOf<String>()
        val moves = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        ScreenCatalog.cases().forEachIndexed { tick, case ->
            shown.value = null
            compose.waitForIdle()
            shown.value = case to tick
            compose.waitForIdle()
            compose.onAllNodes(moves, true).fetchSemanticsNodes()
                .filter {
                    it.config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty()
                }
                .forEach { unnamed += "${case.screen} (${case.state})" }
        }
        assertEquals("", unnamed.joinToString("\n"))
    }
}
