package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo

/**
 * How often the player library loads a part of a song again before the song fails. A stream that is
 * cut off loads again. A file on the device that is at fault is the same at every load, so it fails
 * at once: the library would read a file that ends too early for half a minute.
 */
@UnstableApi
class SongLoadPolicy : DefaultLoadErrorHandlingPolicy(LOAD_RETRIES) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
        val onDevice = SongDataSource.isFile(loadErrorInfo.loadEventInfo.dataSpec.uri)
        return if (onDevice && PlaybackFailures.isOfTheFile(loadErrorInfo.exception)) {
            C.TIME_UNSET
        } else {
            super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    private companion object {
        const val LOAD_RETRIES = 8
    }
}
