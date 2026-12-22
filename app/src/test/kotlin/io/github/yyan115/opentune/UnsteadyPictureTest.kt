package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.yyan115.opentune.pictures.BackgroundWork
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A picture that depends on when a read in the background ends is found the first time it is
 * drawn. The screens here are made for the test: some have the fault, and one does not.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsteadyPictureTest {
    @get:Rule val folder = TemporaryFolder()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val background = BackgroundWork(compose::waitForIdle)
    private var recording: String? = null

    /** Roborazzi draws only while this is set, which the build does for the picture tests alone. */
    @Before fun switchTheDrawingOn() {
        recording = System.setProperty(RECORDING, "true")
    }

    @After fun switchTheDrawingBack() {
        background.finish()
        recording?.let { System.setProperty(RECORDING, it) } ?: System.clearProperty(RECORDING)
    }

    private fun changeOf(content: @Composable () -> Unit): String? {
        background.hold()
        compose.setContent(content)
        compose.waitForIdle()
        val picture = File(folder.root, "picture.png")
        captureScreenRoboImage(picture)
        return background.change(picture)
    }

    @Composable private fun Read(text: suspend () -> String) {
        val shown by produceState("Loading") { value = text() }
        Text(shown)
    }

    @Test fun aScreenThatShowsWhatItReadsInTheBackgroundIsFound() {
        assertNotNull(changeOf { Read { withContext(Dispatchers.IO) { "Loaded" } } })
        assertEquals(
            "Both pictures are kept",
            setOf("picture.png", "picture--after-background-work.png"),
            folder.root.list()!!.toSet()
        )
    }

    @Test fun aScreenThatShowsWhatItComputesInTheBackgroundIsFound() {
        assertNotNull(changeOf { Read { withContext(Dispatchers.Default) { "Computed" } } })
    }

    @Test fun aReadThatFollowsAnotherReadIsFound() {
        assertNotNull(
            changeOf {
                Read {
                    val first = withContext(Dispatchers.IO) { "Loading" }
                    withContext(Dispatchers.IO) { first.replace("ing", "ed") }
                }
            }
        )
    }

    @Test fun aScreenThatShowsWhatItIsGivenIsTheSameBeforeAndAfter() {
        assertNull(
            changeOf {
                Text("Loaded")
                Read { withContext(Dispatchers.IO) { "Loading" } }
            }
        )
        assertEquals(listOf("picture.png"), folder.root.list()!!.toList())
    }

    private companion object {
        const val RECORDING = "roborazzi.test.record"
    }
}
