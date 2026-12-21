package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.UnsavedFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The notes of the files that wait for their song: the newest 100 are kept. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LimitsUnsavedFilesTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun entry(number: Int) =
        UnsavedFiles.Entry("song$number", "file:///music/$number.flac")

    @Test fun theNotesKeepTheNewestOneHundredFiles() {
        for (count in listOf(1, 99, 100, 101, 250)) {
            File(app.filesDir, "unsaved-download-files.txt").delete()
            val notes = UnsavedFiles(app)
            for (number in 1..count) notes.add(entry(number))
            val kept = notes.entries()
            assertEquals("$count files", minOf(count, 100), kept.size)
            assertEquals("The newest of $count files", entry(count), kept.last())
            assertEquals("The oldest of $count files", entry(maxOf(1, count - 99)), kept.first())
        }
    }
}
