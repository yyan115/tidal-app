package io.github.yyan115.opentune

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.WidgetState
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The copy of the cover that the widget shows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetCoverTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.filesDir, "widget-artwork.png")

    private val picture = ByteArrayOutputStream().also {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
    }.toByteArray()

    @Test fun aCoverIsKeptSmall() {
        WidgetState.saveArtwork(context, picture)
        assertEquals(200, WidgetState.artworkBitmap(context)?.width)
    }

    /** Android tells a cover that could not be written whole only with the result of the call. */
    @Test fun aCoverThatCouldNotBeWrittenWholeIsRemoved() {
        // Every write to this file of Linux fails as a write to a full storage does.
        val full = Files.createSymbolicLink(file.toPath(), File("/dev/full").toPath())
        WidgetState.saveArtwork(context, picture)
        assertFalse(Files.exists(full, LinkOption.NOFOLLOW_LINKS))
    }
}
