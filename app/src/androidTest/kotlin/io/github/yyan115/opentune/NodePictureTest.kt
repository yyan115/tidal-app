package io.github.yyan115.opentune

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The picture of a node, which is asked for again when its frame did not come. */
@RunWith(AndroidJUnit4::class)
class NodePictureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun thePictureOfANodeShowsWhatItDraws() {
        compose.setContent { Box(Modifier.size(40.dp).background(Color.Red).testTag("red")) }
        val picture = compose.onNodeWithTag("red").picture().asAndroidBitmap()
        assertEquals(Color.Red.toArgb(), picture.getPixel(picture.width / 2, picture.height / 2))
    }

    private var time = 0L
    private val given = mutableListOf<Long>()

    /** A picture that fails with [errors], one for each call, and takes 40 ms each time. */
    private fun take(vararg errors: String): (Long) -> String = { left ->
        given += left
        time += 40
        errors.getOrNull(given.size - 1)?.let { throw AssertionError(it) }
        "picture"
    }

    @Test fun aFrameThatDidNotComeIsAskedForAgainInTheTimeThatIsLeft() {
        val late = "Failed waiting for PixelCopy!"
        assertEquals("picture", askedAgainWithoutAFrame(100, { time }, take(late)))
        assertEquals(listOf(100L, 60L), given)
    }

    @Test fun anotherFailureIsThrownAtOnce() {
        val _ = assertThrows(AssertionError::class.java) {
            val _ = askedAgainWithoutAFrame(100, { time }, take("The node is gone"))
        }
        assertEquals(listOf(100L), given)
    }

    @Test fun noFrameInTheWholeTimeFails() {
        val late = "Failed waiting for PixelCopy!"
        val _ = assertThrows(AssertionError::class.java) {
            val _ = askedAgainWithoutAFrame(100, { time }, take(late, late, late, late))
        }
        assertEquals(listOf(100L, 60L, 20L), given)
    }
}
