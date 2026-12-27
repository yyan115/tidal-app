package io.github.yyan115.opentune

import android.os.StatFs
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import okio.FileSystem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The files of the covers on a phone are where Coil put them by itself, and they have the room that
 * Coil gave them until 3.6: 2 percent of the whole storage, at least 10 MiB and at most 250 MiB.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class CoverFilesTest {
    private val app
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    @Test fun theCoversKeepTheirFolderAndTheirRoom() {
        val files = (app as SingletonImageLoader.Factory).newImageLoader(app).diskCache!!
        assertEquals(FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "coil3_disk_cache", files.directory)
        val folder = files.directory.toFile().apply { mkdirs() }
        val room = (StatFs(folder.path).totalBytes * 0.02).toLong()
        assertEquals(room.coerceIn(10L * 1024 * 1024, 250L * 1024 * 1024), files.maxSize)
    }
}
