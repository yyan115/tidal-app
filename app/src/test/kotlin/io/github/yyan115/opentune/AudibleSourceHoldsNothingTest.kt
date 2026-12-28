package io.github.yyan115.opentune

import android.os.Handler
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.drm.DrmSessionEventListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.playback.AudibleSources
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The sources that the player makes of the songs of its queue keep nothing of their own for a song
 * that they prepared, beside the source that they watch.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AudibleSourceHoldsNothingTest {
    /** A source that counts what listens to it and who prepared it. */
    private class Counting : MediaSource {
        var listeners = 0
        val callers = mutableListOf<MediaSource.MediaSourceCaller>()

        override fun addEventListener(handler: Handler, eventListener: MediaSourceEventListener) {
            listeners++
        }

        override fun removeEventListener(eventListener: MediaSourceEventListener) {
            listeners--
        }

        override fun addDrmEventListener(handler: Handler, eventListener: DrmSessionEventListener) {
            listeners++
        }

        override fun removeDrmEventListener(eventListener: DrmSessionEventListener) {
            listeners--
        }

        override fun prepareSource(
            caller: MediaSource.MediaSourceCaller,
            playerId: PlayerId,
            bandwidthMeter: BandwidthMeter
        ) {
            callers.add(caller)
        }

        override fun getMediaItem() = MediaItem.EMPTY

        override fun maybeThrowSourceInfoRefreshError() = Unit

        override fun enable(caller: MediaSource.MediaSourceCaller) = Unit

        override fun disable(caller: MediaSource.MediaSourceCaller) = Unit

        override fun createPeriod(
            id: MediaSource.MediaPeriodId,
            allocator: Allocator,
            startPositionUs: Long
        ): MediaPeriod = error("No song is loaded")

        override fun releasePeriod(mediaPeriod: MediaPeriod) = Unit

        override fun releaseSource(caller: MediaSource.MediaSourceCaller) {
            callers.remove(caller)
        }
    }

    private class Sources(private val made: MutableList<Counting>) : MediaSource.Factory {
        override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = this
        override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = this
        override fun getSupportedTypes() = IntArray(0)
        override fun createMediaSource(mediaItem: MediaItem) = Counting().also(made::add)
    }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun theSourcesOfALongQueueListenToNothingOfTheirOwn() {
        val made = mutableListOf<Counting>()
        val sources = AudibleSources(Sources(made)) { true }
        val bandwidth = DefaultBandwidthMeter.getSingletonInstance(
            ApplicationProvider.getApplicationContext<OpenTuneApp>()
        )
        val caller = MediaSource.MediaSourceCaller { _, _ -> }
        repeat(SONGS) {
            val source = sources.createMediaSource(MediaItem.EMPTY)
            source.prepareSource(caller, PlayerId.UNSET, bandwidth)
        }
        assertEquals("Listeners of $SONGS songs", 0, made.sumOf { it.listeners })
        assertEquals(
            "The player alone prepared each",
            SONGS,
            made.count {
                it.callers ==
                    listOf(caller)
            }
        )
    }

    private companion object {
        const val SONGS = 100
    }
}
