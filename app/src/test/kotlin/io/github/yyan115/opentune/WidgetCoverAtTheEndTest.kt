package io.github.yyan115.opentune

import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.playback.NowPlayingWidget
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** A cover for the widget that is still on its way when the player service ends. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [HeldPictures::class])
class WidgetCoverAtTheEndTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    @Test fun aCoverThatIsBeingSavedWhenThePlayerEndsDoesNotStay() {
        val manager = AppWidgetManager.getInstance(stage.app)
        val _ = shadowOf(manager)
            .createWidget(NowPlayingWidget::class.java, R.layout.widget_now_playing)
        val picture = File(stage.app.filesDir, "cover.png").apply { writeBytes(ByteArray(16)) }
        val cover = File(stage.app.filesDir, "widget-artwork.png")
        HeldPictures.hold()
        stage.model.play(stage.songs(1).map { it.copy(artwork = Uri.fromFile(picture).toString()) })
        stage.until("the cover is being read") { HeldPictures.reached.count == 0L }
        // The picture is let go once the end of the service waits for it, or has not waited.
        val main = Thread.currentThread()
        val ended = CountDownLatch(1)
        val release = thread {
            while (main.state != Thread.State.BLOCKED && ended.count > 0) Thread.sleep(1)
            HeldPictures.release.countDown()
        }
        stage.end()
        ended.countDown()
        release.join()
        // A cover that was not waited for arrives a moment after the end.
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)
        while (!cover.exists() && System.nanoTime() < end) Thread.sleep(1)
        assertFalse("The cover of an ended player stays", cover.exists())
    }
}

/** A reader of pictures that holds the picture of a cover until the test lets it go. */
@Implements(BitmapFactory::class)
class HeldPictures {
    companion object {
        @Volatile var reached = CountDownLatch(1)

        @Volatile var release = CountDownLatch(0)

        fun hold() {
            reached = CountDownLatch(1)
            release = CountDownLatch(1)
        }

        @Implementation
        @JvmStatic
        fun decodeByteArray(
            data: ByteArray,
            offset: Int,
            length: Int,
            options: BitmapFactory.Options?
        ): Bitmap? {
            // A picture of the test is as wide as the part of the data that holds it is long.
            val side = minOf(length, data.size - offset)
            if (options?.inJustDecodeBounds == true) {
                options.outWidth = side
                return null
            }
            reached.countDown()
            assertTrue(release.await(10, TimeUnit.SECONDS))
            return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        }
    }
}
