package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.playback.QueueResumption
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * After a restart of the phone Android asks for the last song, to offer it in the quick settings.
 * It reads no address of a cover that only the app can open, so the answer brings the picture.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LastSongCoverTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private fun cover(): File {
        val picture = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, picture))
        return File(stage.app.filesDir, "cover.png").apply { writeBytes(picture.toByteArray()) }
    }

    @Test fun theLastSongThatAndroidAsksForBringsItsCover() {
        val cover = cover()
        val song = stage.songs(1)[0].copy(artwork = Uri.fromFile(cover).toString())
        stage.play(listOf(song))
        stage.pass(1_500)
        val scope = CoroutineScope(Dispatchers.Main)
        try {
            val answer = QueueResumption(stage.app, stage.player, scope).resume(false)
            stage.until("Android has its answer") { answer.isDone }
            val item = answer.get().mediaItems.single()
            assertArrayEquals(cover.readBytes(), item.mediaMetadata.artworkData)
        } finally {
            scope.cancel()
        }
    }
}
