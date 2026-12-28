package io.github.yyan115.opentune

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.WidgetCover
import io.github.yyan115.opentune.playback.WidgetState
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    /** Shows [covers] one after the other. The picture of the last one is ready first. */
    private fun keptOf(covers: List<String?>): List<String> = runBlocking {
        class Picture {
            val asked = CountDownLatch(1)
            val ready = CountDownLatch(1)
        }
        val pictures = covers.filterNotNull().filter { "://" in it && !it.startsWith("ftp") }
            .associateWith { Picture() }
        val kept = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val widget = WidgetCover(scope, { address ->
            val picture = pictures.getValue(address)
            picture.asked.countDown()
            assertTrue(address, picture.ready.await(20, TimeUnit.SECONDS))
            address.toByteArray()
        }) { bytes -> kept += bytes?.let(::String) ?: "none" }
        for (cover in covers) {
            widget.show(cover)
            pictures[cover]?.let { assertTrue(cover, it.asked.await(20, TimeUnit.SECONDS)) }
        }
        val works = scope.coroutineContext.job.children.toList()
        pictures.values.reversed().forEach { it.ready.countDown() }
        withTimeout(20_000) { works.forEach { it.join() } }
        kept.toList()
    }

    // Fixes: Cover of an earlier song staying on the widget
    // Fixes the kind (table): Cover of an earlier song staying on the widget
    @Test fun aCoverThatComesLateIsNotKept() {
        val rows = mapOf(
            listOf("https://a", "https://b") to listOf("https://b"),
            listOf("https://a", "file:///b", "https://c") to listOf("https://c"),
            // The songs of an account leave the queue, and nothing plays then.
            listOf("https://a", null) to listOf("none"),
            listOf("https://a", "ftp://b") to listOf("none")
        )
        for ((covers, kept) in rows) assertEquals("$covers", kept, keptOf(covers))
    }
}
