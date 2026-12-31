package io.github.yyan115.opentune

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The buttons of the header are below the camera of the phone, also when the system reports a
 * status bar that ends above it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class HeaderBelowTheCameraTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    @Before fun open() {
        // The model asks for the playback service, which does not run here.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        app.settings.update { it.copy(welcomeDone = true, setupPending = false, offline = false) }
        val model = ViewModelProvider(
            compose.activity,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[MainViewModel::class.java]
        compose.setContent {
            val state by model.state.collectAsStateWithLifecycle()
            OpenTuneTheme("dark") { OpenTuneRoot(model, state) }
        }
    }

    /** Where the button of Settings starts on a phone with a status bar and a camera. */
    private fun settingsBelow(statusBar: Int, camera: Int): Float {
        val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBar, 0, 0))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, camera, 0, 0))
            .build()
        compose.runOnUiThread {
            val _ = ViewCompat.dispatchApplyWindowInsets(content.getChildAt(0), insets)
        }
        compose.waitForIdle()
        val settings = compose.activity.getString(R.string.nav_settings)
        return compose.onNodeWithContentDescription(settings).fetchSemanticsNode().positionInRoot.y
    }

    // Fixes: Buttons under the camera at the top when the status bar ends above it
    @Test fun theHeaderKeepsClearOfACameraThatReachesBelowTheStatusBar() {
        val top = settingsBelow(statusBar = 60, camera = 130)
        assertTrue("The button of Settings starts at $top, under the camera of 130", top >= 130)
    }
}
