package io.github.yyan115.opentune

import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage

/** What Compose says when no frame came in the time that it had for one. */
private const val NO_FRAME = "Failed waiting for PixelCopy!"

/**
 * The picture of this node. Compose gives up after two seconds without a frame and throws, also
 * inside a wait of 30 s, which ends with it then. So the picture has [limitMillis], and it is
 * asked for again when no frame came and time is left.
 */
fun SemanticsNodeInteraction.picture(limitMillis: Long = 15_000): ImageBitmap =
    askedAgainWithoutAFrame(limitMillis) { captureToImage(it) }

/** Calls [take] with the time that is left, again while it fails for a frame that did not come. */
internal fun <T> askedAgainWithoutAFrame(
    limitMillis: Long,
    now: () -> Long = SystemClock::uptimeMillis,
    take: (Long) -> T
): T {
    val end = now() + limitMillis
    while (true) {
        val asked = runCatching { take(maxOf(1L, end - now())) }
        val failure = asked.exceptionOrNull() ?: return asked.getOrThrow()
        if (NO_FRAME !in failure.message.orEmpty() || now() >= end) throw failure
    }
}
