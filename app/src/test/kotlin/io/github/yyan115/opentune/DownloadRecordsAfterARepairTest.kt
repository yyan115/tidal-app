package io.github.yyan115.opentune

import android.content.ContentValues
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadFiles
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/** A repair can keep the song of a download and lose the record of its file. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadRecordsAfterARepairTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val storage = FakeStorage.install(app)
    private val database get() = app.getDatabasePath("library.db")

    @After fun close() = app.library.close()

    /** A file that a download made in the media store, as Android 10 and later keep it. */
    private fun inTheMediaStore(name: String): String {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
        val collection = MediaStore.Audio.Media.getContentUri("external_primary")
        val uri = app.contentResolver.insert(collection, values)!!
        val visible = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        val _ = app.contentResolver.update(uri, visible, null, null)
        return "$uri"
    }

    private fun repair() {
        app.library.close()
        DamagedLibraries.waits(database)
        ReflectionHelpers.setField(app, "library\$delegate", lazyOf(LibraryStore(app)))
    }

    @Test fun theRecordsThatARepairLostAreWrittenAgain() {
        val picked = "${storage.put("Picked.wav", ByteArray(16))}"
        val shared = inTheMediaStore("Shared.flac")
        val cases = listOf(
            Triple("7", picked, DocumentKey.of(picked)),
            Triple("8", shared, DownloadFiles.keyOf("Shared.flac"))
        )
        for ((id, address, key) in cases) {
            app.library.saveDownload(Track(id, "Song $id", "Artist", localUri = address), key)
        }
        // A song of the listener and a song without a file get no record.
        app.library.save(Track("local:1", "Own", "Me", localUri = picked + "x"))
        app.library.save(Track("9", "Streamed", "Artist"))
        app.library.writableDatabase.delete("download_files", null, null)
        repair()
        for ((id, _, key) in cases) assertEquals(id, app.library.downloadTrackIdFor(key))
        val records = app.library.readableDatabase.rawQuery("SELECT * FROM download_files", null)
        assertEquals(cases.size, records.use { it.count })
    }
}
