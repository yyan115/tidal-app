package io.github.yyan115.opentune

import android.app.Application
import android.os.StatFs
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.network.HttpException
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.data.coverFiles
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowStatFs

private const val MIB = 1024L * 1024
private const val GIB = 1024 * MIB

@Implements(StatFs::class)
class UnreadableStorage {
    @Suppress("ktlint:standard:function-naming", "FunctionNaming", "UnusedParameter")
    @Implementation
    protected fun __constructor__(path: String): Unit =
        throw IllegalArgumentException("Invalid path: $path")
}

/** What the loader of the covers keeps in its files, and how much room they have. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CoverLoaderTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val picture get() = MockResponse().setHeader("Content-Type", "image/png").setBody("PNG")

    private fun loaderOfTheApp() = (app as SingletonImageLoader.Factory).newImageLoader(app)

    /** Every file system of the phone has this size, and this much of it is free. */
    private fun storage(total: Long, free: Long) {
        val blocks = { bytes: Long -> (bytes / ShadowStatFs.BLOCK_SIZE).toInt() }
        ShadowStatFs.registerStats("/", blocks(total), blocks(free), blocks(free))
    }

    /**
     * Asks for one cover several [times]. Returns where it came from each time, or the status code
     * that the server answered, and at the end the number of the requests.
     */
    private fun load(vararg answers: MockResponse, times: Int): List<Any> =
        promptServer().use { server ->
            answers.forEach(server::enqueue)
            val request = ImageRequest.Builder(app)
                .data(server.url("/images/a/b/640x640.jpg").toString())
                // A picture in memory would hide what comes from the files.
                .memoryCachePolicy(CachePolicy.DISABLED)
                .decoderFactory { _, _, _ -> Decoder { DecodeResult(ColorImage(), false) } }
                .build()
            val loader = loaderOfTheApp()
            val results = runBlocking { List(times) { loader.execute(request) } }
            loader.shutdown()
            results.map { result ->
                when (result) {
                    is SuccessResult -> result.dataSource
                    is ErrorResult -> (result.throwable as HttpException).response.code
                }
            } + server.requestCount
        }

    /** A cache may keep each of these answers, and Coil does it when it is not told otherwise. */
    @Test fun aCoverThatWasMissingIsAskedForAgain() {
        for (code in listOf(300, 301, 404, 405, 410, 414, 501)) {
            val answers = load(MockResponse().setResponseCode(code), picture, times = 2)
            assertEquals(listOf(code, DataSource.NETWORK, 2), answers)
        }
    }

    @Test fun aCoverThatCameIsKept() {
        for (code in listOf(200, 299)) {
            val answers = load(picture.setResponseCode(code), times = 3)
            assertEquals(listOf(DataSource.NETWORK, DataSource.DISK, DataSource.DISK, 1), answers)
        }
    }

    /** Coil 3.7 by itself would give the covers 20 MiB here. */
    @Test fun aPhoneWithLittleFreeSpaceKeepsItsRoomForCovers() {
        storage(total = 128 * GIB, free = GIB)
        assertEquals(250 * MIB, loaderOfTheApp().diskCache!!.maxSize)
    }

    /** Coil gave the covers 2 percent of the storage, at least 10 MiB and at most 250 MiB. */
    @Test fun theRoomForCoversFollowsTheSizeOfTheStorageAndNotItsFreePart() {
        // The storage, its free part and the room for the covers.
        val rooms = listOf(
            Triple(128 * GIB, 60 * GIB, 250 * MIB),
            Triple(128 * GIB, 0L, 250 * MIB),
            Triple(8 * GIB, 100 * MIB, 171_798_691L),
            Triple(256 * MIB, 0L, 10 * MIB)
        )
        for ((total, free, room) in rooms) {
            storage(total, free)
            val message = "A storage of $total bytes with $free free"
            assertEquals(message, room, coverFiles(app).maxSize)
        }
    }

    /** Android refuses to tell the size of a storage that it cannot read, and the covers load. */
    @Config(shadows = [UnreadableStorage::class])
    @Test
    fun aStorageThatCannotBeReadGivesTheSmallestRoom() {
        assertEquals(10 * MIB, coverFiles(app).maxSize)
        assertEquals(listOf(DataSource.NETWORK, 1), load(picture, times = 1))
    }

    /** The covers that a phone already has stay, because their folder is the same. */
    @Test fun theCoversAreInTheFolderThatCoilTakesByItself() {
        val folder = app.cacheDir.resolve("coil3_disk_cache").toOkioPath()
        assertEquals(folder, loaderOfTheApp().diskCache!!.directory)
    }

    @Test fun everyLoaderOfTheAppHasTheSameFiles() {
        assertSame(loaderOfTheApp().diskCache, loaderOfTheApp().diskCache)
    }
}
