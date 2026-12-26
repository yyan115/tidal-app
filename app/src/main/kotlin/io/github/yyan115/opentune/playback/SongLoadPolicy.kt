package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.data.ServerWaits
import io.github.yyan115.opentune.data.serverWait
import kotlin.random.Random

/**
 * How often the player library loads a part of a song again before the song fails. A stream that is
 * cut off loads again. A file on the device that is at fault is the same at every load, so it fails
 * at once: the library would read a file that ends too early for half a minute.
 *
 * A stream is loaded again after the wait of the library with a random part, or after the wait that
 * the server asked for (see [RetryBackoff]). A song plays on from its buffer during a short wait.
 * When a server asks for waits that take more than [LONGEST_LOAD_WAIT_MS] together, the song ends,
 * and [PlaybackRecovery] waits in its place and tells the listener that the song failed. [waits]
 * hears of every failure at once.
 */
@UnstableApi
class SongLoadPolicy(private val waits: ServerWaits, private val random: Random = Random.Default) :
    DefaultLoadErrorHandlingPolicy(LOAD_RETRIES) {
    /** The milliseconds that each load waited so far, by its number, until the load is over. */
    private val waited = HashMap<Long, Long>()

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
        val error = loadErrorInfo.exception
        val wait = super.getRetryDelayMsFor(loadErrorInfo)
        if (SongDataSource.isFile(loadErrorInfo.loadEventInfo.dataSpec.uri)) {
            return if (PlaybackFailures.isOfTheFile(error)) C.TIME_UNSET else wait
        }
        waits.heard(error)
        if (wait == C.TIME_UNSET) return wait
        val asked = serverWait(error)
        val load = loadErrorInfo.loadEventInfo.loadTaskId
        val next = RetryBackoff.wait(wait, asked, random)
        val sum = (waited[load] ?: 0) + next
        if (asked != null && sum > LONGEST_LOAD_WAIT_MS) return C.TIME_UNSET
        waited[load] = sum
        return next
    }

    override fun onLoadTaskConcluded(loadTaskId: Long) {
        val _ = waited.remove(loadTaskId)
    }

    private companion object {
        const val LOAD_RETRIES = 8
        const val LONGEST_LOAD_WAIT_MS = 30_000L
    }
}
