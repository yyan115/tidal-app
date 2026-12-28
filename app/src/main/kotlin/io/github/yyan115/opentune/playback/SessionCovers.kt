package io.github.yyan115.opentune.playback

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture

/** Takes a cover from the phone alone in [offline] mode, and else from the network as well. */
fun ImageRequest.Builder.asOfflineMode(offline: Boolean): ImageRequest.Builder =
    networkCachePolicy(if (offline) CachePolicy.DISABLED else CachePolicy.ENABLED)

/**
 * The covers of the player notification, the lock screen and the controllers. They come from the
 * pictures that the screens keep, so a downloaded song has its cover there in offline mode too, and
 * a cover that is on the phone is not asked for again.
 */
@UnstableApi
class SessionCovers(private val context: Context, private val offline: () -> Boolean) :
    BitmapLoader {
    private val decoder by lazy { DataSourceBitmapLoader.Builder(context).build() }

    override fun supportsMimeType(mimeType: String) = decoder.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        decoder.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val answer = SettableFuture.create<Bitmap>()
        // The copy in memory can have the size of a small tile. Another process cannot draw a
        // picture that is in the memory of the graphics card.
        val request = ImageRequest.Builder(context).data(uri.toString()).size(Size.ORIGINAL)
            .memoryCachePolicy(CachePolicy.DISABLED).allowHardware(false)
            .asOfflineMode(offline())
            .listener(
                onCancel = { answer.cancel(false) },
                onError = { _, result -> answer.setException(result.throwable) },
                onSuccess = { _, result -> answer.set(result.image.toBitmap()) }
            ).build()
        val running = SingletonImageLoader.get(context).enqueue(request)
        answer.addListener(
            { if (answer.isCancelled) running.dispose() },
            MoreExecutors.directExecutor()
        )
        return answer
    }
}
