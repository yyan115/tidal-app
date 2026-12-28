package io.github.yyan115.opentune.playback

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val saving = Mutex()
    private var running: Job? = null

    /** Shows the picture at [address], which is a file or an https address. */
    fun show(address: String?) {
        running?.cancel()
        running = scope.launch(worker) {
            val bytes = address?.takeIf { it.startsWith("https://") || it.startsWith("file:") }
                ?.let(read)
            // One picture is written at a time, and only while its song is the last one.
            saving.withLock {
                ensureActive()
                save(bytes)
            }
        }
    }
}
