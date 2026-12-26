package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the library says about a song file of every kind that a listener can add, and which kinds it
 * does not take because Android cannot open them or the player cannot play them.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SongFormatsTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp

    private fun added(kind: SongKind): String {
        val assets = instrumentation.context.assets
        val file = File(app.filesDir, "format.${kind.extension}")
        file.writeBytes(kind.file { name -> assets.open(name).use { it.readBytes() } })
        val song = try {
            runBlocking {
                app.importer.import(Uri.fromFile(file), size = file.length(), direct = true)
            }
        } catch (_: IOException) {
            return REFUSED
        } catch (_: RuntimeException) {
            // Android refuses a file that it cannot open with an error of this kind.
            return REFUSED
        } finally {
            file.delete()
        }
        val rate = song.quality.orEmpty().substringAfterLast(" · ")
        val length = kind.millis.takeIf { song.durationMs in it - 60..it + 60 } ?: song.durationMs
        val samples = "${kind.rate / 1_000 * 2 * (kind.bits ?: 0)} kbps"
        return song.quality.orEmpty().removeSuffix(" · $rate") + ", $length ms" +
            if (kind.pcm != null && rate != samples) ", $rate and not $samples" else ""
    }

    // Fixes: Wrong format or length shown for some song files
    @Test fun aFileOfEveryKindIsShownWithItsFormatAndItsLength() {
        val seen = SongKinds.all.associate { it.name to added(it) }
        val expected = SongKinds.all.associate { kind ->
            kind.name to if (kind.taken) "${kind.label}, ${kind.millis} ms" else REFUSED
        }
        assertEquals(expected.entries.joinToString("\n"), seen.entries.joinToString("\n"))
    }

    private companion object {
        const val REFUSED = "refused"
    }
}
