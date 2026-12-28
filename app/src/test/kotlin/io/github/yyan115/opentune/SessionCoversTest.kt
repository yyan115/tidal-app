package io.github.yyan115.opentune

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.google.common.util.concurrent.ListenableFuture
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.playback.SessionCovers
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** Where the cover of the notification and the lock screen comes from. */
@UnstableApi
@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionCoversTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = promptServer()
    private val asked = CopyOnWriteArrayList<String>()
    private var offline = false
    private val covers = SessionCovers(context) { offline }

    private val picture = ByteArrayOutputStream().also {
        val bitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
    }.toByteArray()

    @Before fun theServerHasEveryCover() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path.orEmpty()
                return MockResponse().setBody(Buffer().write(picture))
            }
        }
        server.start()
        val client = OkHttpClient()
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(context)
                .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
                .diskCache { DiskCache.Builder().directory(folder.root.toOkioPath()).build() }
                .build()
        )
    }

    @After fun close() {
        SingletonImageLoader.reset()
        server.shutdown()
    }

    /** The width of the picture of the song [name], or 0 when there is none. */
    private fun widthOf(name: String): Int {
        val answer: ListenableFuture<Bitmap> =
            covers.loadBitmap(Uri.parse(server.url("/$name").toString()))
        val end = System.nanoTime() + 20_000_000_000L
        while (!answer.isDone) {
            assertTrue("After 20 s", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
        }
        return runCatching { answer.get().width }.getOrDefault(0)
    }

    @Test fun aCoverIsAskedForOnceAndNeverInOfflineMode() {
        offline = true
        assertEquals("A cover that is not on the phone", 0, widthOf("first"))
        assertEquals("Requests in offline mode", emptyList<String>(), asked)
        offline = false
        assertEquals("With the network", 640, widthOf("first"))
        assertEquals("The same cover again", 640, widthOf("first"))
        offline = true
        assertEquals("A cover that is on the phone", 640, widthOf("first"))
        assertEquals("Another one", 0, widthOf("second"))
        assertEquals("All requests", listOf("/first"), asked)
    }

    @Test fun aCoverThatNobodyWaitsForEndsItsRequest() {
        val answer = covers.loadBitmap(Uri.parse(server.url("/first").toString()))
        assertTrue(answer.cancel(false))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(answer.isCancelled)
        assertEquals("The next cover", 640, widthOf("second"))
    }
}
