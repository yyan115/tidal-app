package io.github.yyan115.opentune

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.SongDataSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongDataSourceTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun DataSource.readAll(address: Uri): ByteArray {
        open(DataSpec(address))
        val all = ByteArrayOutputStream()
        val buffer = ByteArray(1_000)
        try {
            while (true) {
                val count = read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) return all.toByteArray()
                all.write(buffer, 0, count)
            }
        } finally {
            close()
        }
    }

    // Fixes: Replaced song file on the device playing its old content
    @Test fun aFileThatIsReplacedIsReadAsItIsNow() {
        val files = DefaultDataSource.Factory(context)
        val cache = SimpleCache(
            folder.newFolder("cache"),
            NoOpCacheEvictor(),
            StandaloneDatabaseProvider(context)
        )
        try {
            val streams = CacheDataSource.Factory().setCache(cache)
                .setUpstreamDataSourceFactory(files)
            val songs = DataSource.Factory {
                SongDataSource(files.createDataSource(), streams.createDataSource())
            }
            val song = File(folder.root, "song.flac")
            for (size in listOf(3_000, 7_000, 0, 500)) {
                val content = ByteArray(size) { (it * 31 + size).toByte() }
                song.writeBytes(content)
                assertArrayEquals(
                    "$size bytes",
                    content,
                    songs.createDataSource().readAll(Uri.fromFile(song))
                )
            }
            assertTrue("A file gets no copy in the cache", cache.keys.isEmpty())
        } finally {
            cache.release()
        }
    }

    // Fixes the kind (table): Replaced song file on the device playing its old content
    @Test fun everyAddressOnTheDeviceIsReadFromItsPlaceAndEveryOtherOneFromTheStreams() {
        val addresses = mapOf(
            "file:///storage/emulated/0/Music/song.flac" to "file",
            "/storage/emulated/0/Music/song.flac" to "file",
            "content://media/external/audio/media/12" to "file",
            "content://com.android.externalstorage.documents/tree/a/document/b" to "file",
            "https://example.com/song.flac" to "stream",
            "http://127.0.0.1:8080/content/file/song.flac" to "stream",
            "data:application/dash+xml;base64,AAAA" to "stream"
        )
        for ((address, place) in addresses) {
            val source = SongDataSource(
                ByteArrayDataSource("file".toByteArray()),
                ByteArrayDataSource("stream".toByteArray())
            )
            assertEquals(address, place, source.readAll(Uri.parse(address)).decodeToString())
            assertNull("A closed source has no address", source.uri)
        }
    }

    @Test fun aSourceThatFailedToOpenCanBeClosedAndUsedAgain() {
        val broken = object : DataSource by ByteArrayDataSource(ByteArray(1)) {
            override fun open(dataSpec: DataSpec): Long = throw IOException("cut off")
        }
        val source = SongDataSource(ByteArrayDataSource("file".toByteArray()), broken)
        val failed = runCatching { source.readAll(Uri.parse("https://example.com/song")) }
        assertEquals("cut off", failed.exceptionOrNull()?.message)
        assertEquals("file", source.readAll(Uri.parse("file:///song")).decodeToString())
    }
}
