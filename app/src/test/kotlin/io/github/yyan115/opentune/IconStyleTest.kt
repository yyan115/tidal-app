package io.github.yyan115.opentune

import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import io.github.yyan115.opentune.ui.OpenTuneIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The icons of the app are drawn in one style: a grid of 24 units, and strokes of 1.5 units with
 * round ends and round corners. Parts that are solid have no stroke, except a part that is filled,
 * which keeps the stroke so that its corners are as round as the others.
 */
class IconStyleTest {
    private val icons: Map<String, ImageVector> = OpenTuneIcons::class.java.methods.filter {
        it.returnType == ImageVector::class.java && it.parameterCount == 0 &&
            it.name.startsWith("get")
    }.associate { it.name.removePrefix("get") to it.invoke(OpenTuneIcons) as ImageVector }

    private fun paths(icon: ImageVector) = icon.root.map { it as VectorPath }

    @Test fun theIconsAreFound() {
        assertTrue("Found ${icons.size} icons", icons.size >= 30)
    }

    @Test fun everyIconIsDrawnOnTheGridOf24Units() {
        val wrong = icons.filter { (_, icon) ->
            icon.viewportWidth != 24f || icon.viewportHeight != 24f ||
                icon.defaultWidth.value != 24f || icon.defaultHeight.value != 24f
        }.keys
        assertTrue("These icons are on another grid: $wrong", wrong.isEmpty())
    }

    @Test fun everyStrokeHasTheWeightAndTheRoundEndsOfTheOthers() {
        val wrong = icons.filter { (_, icon) ->
            paths(icon).any {
                it.stroke != null && (
                    it.strokeLineWidth != 1.5f || it.strokeLineCap != StrokeCap.Round ||
                        it.strokeLineJoin != StrokeJoin.Round
                    )
            }
        }.keys
        assertTrue("These icons have another stroke: $wrong", wrong.isEmpty())
    }

    // Fixes: Picture in picture icon on the video button
    @Test fun pictureInPictureIsAScreenWithASolidWindow() {
        val icon = icons.getValue("PictureInPicture")
        val parts = paths(icon)
        assertEquals("A screen and a window", 2, parts.size)
        assertNull("The screen is an outline only", parts[0].fill)
        assertNotNull("The screen has a stroke", parts[0].stroke)
        assertNotNull("The window is painted", parts[1].fill)
        assertNotNull("The window keeps the stroke of the others", parts[1].stroke)
    }
}
