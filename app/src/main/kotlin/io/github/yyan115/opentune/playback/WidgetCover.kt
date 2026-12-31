package io.github.yyan115.opentune.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.mayLoadPicture
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Request

/** The picture at [address], or null when it may not be loaded or cannot be read. */
@UnstableApi
internal fun OpenTuneApp.widgetPicture(address: String): ByteArray? = runCatching {
    if (!mayLoadPicture(address)) {
        null
    } else if (address.startsWith("file:")) {
        File(Uri.parse(address).path.orEmpty()).readBytes()
    } else {
        http.newCall(Request.Builder().url(address).build()).execute().use { response ->
            if (response.isSuccessful) {
                response.body.bytes()
            } else {
                debugLog.fault(Fault.WIDGET_FAILED, "cover not fetched: HTTP ${response.code}")
                null
            }
        }
    }
}.onFailure {
    debugLog.fault(Fault.WIDGET_FAILED, "cover not fetched", it)
}.getOrNull()

/**
 * The cover that the widget shows. [read] gives the picture at an address and [save] keeps it,
 * where null stands for no picture. A picture can take longer than the one of the song after it,
 * and it is not kept then. [show] is called on the main thread.
 */
internal class WidgetCover(
    private val scope: CoroutineScope,
    private val read: (address: String) -> ByteArray?,
    private val worker: CoroutineDispatcher = Dispatchers.IO,
    private val save: (ByteArray?) -> Unit
) {
    private val saving = Any()
    private var running: Job? = null

    /** Shows the picture at [address], which is a file or an https address. */
    fun show(address: String?) {
        running?.cancel()
        running = scope.launch(worker) {
            val bytes = address?.takeIf { it.startsWith("https://") || it.startsWith("file:") }
                ?.let(read)
            // One picture is written at a time, and only while its song is the last one.
            synchronized(saving) {
                ensureActive()
                save(bytes)
            }
        }
    }

    /** Drops the picture on its way and the one that is kept, at once, before the player ends. */
    fun end() {
        running?.cancel()
        synchronized(saving) { save(null) }
    }
}
