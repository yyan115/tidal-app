package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SetupScreen
import io.github.yyan115.opentune.ui.WelcomeScreen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On a wide screen, such as a tablet or an open foldable, the buttons of the first screens and the
 * top of a playlist keep the width of a phone and stand in the middle. On a phone they span the
 * screen as before.
 */
// Fixes: Buttons spanning the whole screen on tablets
@UnstableApi
@RunWith(AndroidJUnit4::class)
class WideScreenTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val size = mutableStateOf(DpSize(1280.dp, 800.dp))

    /**
     * The share of the width of the screen that the element [tag] takes, and whether it stands in
     * the middle. Measured in pixels, see HomeContinueCardTest.
     */
    private fun share(tag: String): Pair<Float, Boolean> {
        compose.waitForIdle()
        // The box with the forced size is smaller than the window of a device on its side.
        val root = compose.onNodeWithTag("wide-screen").fetchSemanticsNode().boundsInRoot
        val bounds = compose.onNodeWithTag(
            tag,
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot
        val centred = kotlin.math.abs((bounds.left - root.left) - (root.right - bounds.right)) <
            root.width * 0.02f
        return bounds.width / root.width to centred
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            // The camera and the bar of a phone on its side take room on one side only.
            val whole = DeviceConfigurationOverride.WindowInsets(WindowInsetsCompat.CONSUMED)
            val forced = DeviceConfigurationOverride.ForcedSize(size.value)
            DeviceConfigurationOverride(whole then forced) {
                OpenTuneTheme("light") { Box(Modifier.testTag("wide-screen")) { content() } }
            }
        }
    }

    /**
     * A button of 600 dp on a screen of 1280 dp takes less than half of it, and one that spans a
     * phone of 412 dp takes most of it.
     */
    private fun check(tag: String) {
        size.value = DpSize(1280.dp, 800.dp)
        val (wide, centred) = share(tag)
        assertTrue("$tag on a wide screen takes $wide of it", wide < 0.5f)
        assertTrue("$tag stands in the middle of a wide screen", centred)
        compose.runOnIdle { size.value = DpSize(412.dp, 915.dp) }
        val (narrow, _) = share(tag)
        assertTrue("$tag on a phone takes $narrow of it", narrow > 0.8f)
    }

    @Test fun theSignInButtonKeepsTheWidthOfAPhone() {
        show { WelcomeScreen({}, {}) }
        check("welcome-sign-in")
    }

    @Test fun theButtonOfThePermissionsKeepsTheWidthOfAPhone() {
        show { SetupScreen("", {}, {}) }
        check("setup-continue")
    }

    @Test fun theTopOfAPlaylistKeepsTheWidthOfAPhone() {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val songs = (1..3).map { Track("wide$it", "Song $it", "Artist") }
        val state = AppState(
            settings = Settings(welcomeDone = true, offline = true),
            opened = Fixtures.opened(
                Release("p1", "Playlist", "Owner", type = ReleaseType.PLAYLIST),
                songs
            )
        )
        show { DetailScreen(state, model, { _, _ -> }) }
        check("detail-header")
    }
}
