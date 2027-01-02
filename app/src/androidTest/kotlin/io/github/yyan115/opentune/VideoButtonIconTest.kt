package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MusicVideo
import io.github.yyan115.opentune.ui.OpenTuneIcons
import io.github.yyan115.opentune.ui.OpenTuneTheme
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The button of the video player that shrinks the video into a small window shows the icon of
 * picture in picture. The test draws each icon on its own, white on black as in the player, and
 * then the player as the app shows it, and compares the pictures. The two are never on the screen
 * together: on Android 10 the surface of a video erases everything that its window drew before it.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class VideoButtonIconTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** Whether the player is on the screen, in place of the icons to compare it with. */
    private val player = mutableStateOf(false)

    @After fun close() {
        compose.runOnIdle { player.value = false }
        // The screen lets go of the player here, on the main thread. What is left when the rule
        // ends runs on the thread of the test, which the player refuses.
        compose.waitForIdle()
    }

    /** The sign of full screen, which no control of the app has. */
    private val fullScreenSign = ImageVector.Builder("FullScreen", 24.dp, 24.dp, 24f, 24f).addPath(
        PathParser().parsePathString("M4 9V4H9 M15 4H20V9 M20 15V20H15 M9 20H4V15").toNodes(),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.5f
    ).build()

    @Composable
    private fun Reference(icon: ImageVector, name: String) {
        Box(Modifier.background(Color.Black)) { Icon(icon, name, tint = Color.White) }
    }

    /** The pixels of the icon with a name, row after row. */
    private fun pixels(name: String): IntArray {
        val bitmap = compose.onNode(hasContentDescription(name), useUnmergedTree = true)
            .picture().asAndroidBitmap()
        return IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
    }

    /** The pixels of an icon once the screen has drawn it. */
    private fun drawn(name: String): IntArray {
        var picture = IntArray(0)
        compose.waitUntil(10_000) {
            picture = pixels(name)
            picture.any { (it and 0xFF) > 200 }
        }
        return picture
    }

    /**
     * The pixels of the button as the display shows it. A video lies under it, so Compose takes a
     * picture of the whole display for it, which fails without a second try when Android gives
     * none. The picture counts once its edge is black and something in it is light.
     */
    private fun buttonOnTheDisplay(name: String): IntArray {
        var picture = IntArray(0)
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            val _ = DisplayPicture.drawFrame(compose, 2_000)
            val icon = compose.onNode(hasContentDescription(name), useUnmergedTree = true)
                .fetchSemanticsNode()
            val (width, height) = icon.size
            val screen = DisplayPicture.ofTheApp()
            val left = icon.positionOnScreen.x.roundToInt()
            val top = icon.positionOnScreen.y.roundToInt()
            picture = IntArray(width * height)
            screen.getPixels(picture, 0, width, left, top, width, height)
            screen.recycle()
            val edge = picture.filterIndexed { i, _ ->
                i % width == 0 || i % width == width - 1 || i < width || i >= width * (height - 1)
            }
            edge.all { (it and 0xFF) < 48 } && picture.any { (it and 0xFF) > 200 }
        }
        return picture
    }

    /** The number of pixels that differ clearly between two pictures of the same size. */
    private fun differences(a: IntArray, b: IntArray): Int {
        assertEquals("The pictures have the same size", a.size, b.size)
        return a.indices.count { i ->
            (0..2).any { shift ->
                val x = (a[i] shr (8 * shift)) and 0xFF
                val y = (b[i] shr (8 * shift)) and 0xFF
                kotlin.math.abs(x - y) > 48
            }
        }
    }

    // Fixes: Picture in picture icon on the video button
    @Test fun theButtonThatShrinksTheVideoShowsThePictureInPictureIcon() {
        val video = Release("video1", "A video", "An artist", type = ReleaseType.VIDEO)
        compose.setContent {
            OpenTuneTheme("dark") {
                MusicVideo(video.takeIf { player.value }, offline = true, onClose = {})
                if (!player.value) {
                    Column {
                        Reference(OpenTuneIcons.PictureInPicture, "reference picture in picture")
                        Reference(fullScreenSign, "reference full screen")
                    }
                }
            }
        }
        val pip = drawn("reference picture in picture")
        val fullScreen = drawn("reference full screen")
        compose.runOnIdle { player.value = true }
        val button = buttonOnTheDisplay("Picture in picture")
        assertTrue("The two icons are different pictures", differences(pip, fullScreen) > 20)
        assertEquals(
            "Pixels of the button that differ from the picture in picture icon",
            0,
            differences(button, pip)
        )
        assertTrue(
            "The button does not show the full screen icon",
            differences(button, fullScreen) > 20
        )
    }
}
