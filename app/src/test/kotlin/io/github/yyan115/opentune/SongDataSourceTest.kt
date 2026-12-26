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
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.SongDataSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongDataSourceTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun DataSource.readAll(address: Uri): ByteArray {
        val all = ByteArrayOutputStream()
        val buffer = ByteArray(1_000)
        try {
            open(DataSpec(address))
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

    /**
     * A network that asks for a login answers with its page once. The cache of the streams keeps
     * the song that the next try gets, and a later read asks for nothing.
     */
    // Fixes: Login page of a network saved as a song
    @Test fun aPageInPlaceOfAStreamIsRefusedAndTheNextTryReadsTheSong() {
        val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
        val song = ByteArray(3_000) { (it * 31).toByte() }
        val answers = ArrayDeque(
            listOf(
                "<html>Log in</html>".toResponseBody("text/html".toMediaType()),
                song.toResponseBody()
            )
        )
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("")
                .code(200).body(answers.removeFirst()).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        val address = Uri.parse("https://audio.example.test/seg1.m4s")
        fun read() = app.sources.dataSource().createDataSource().readAll(address)
        assertThrows(HttpDataSource.InvalidContentTypeException::class.java) { val _ = read() }
        assertArrayEquals("The next try", song, read())
        assertArrayEquals("From the cache", song, read())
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
