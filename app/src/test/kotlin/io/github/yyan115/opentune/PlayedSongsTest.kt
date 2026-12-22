package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.ResolvingSource
import io.github.yyan115.opentune.playback.unresolvedItem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The player keeps the source of every song that it played until the song leaves the queue. So what
 * a source holds after its song is known adds up over a long queue: a thread for each song, with
 * the memory that Android gives to a thread.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayedSongsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun manifest(id: String) = """<?xml version="1.0"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT30S"
            minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011"><Period>
        <AdaptationSet mimeType="audio/mp4"><Representation id="1" codecs="flac"
            bandwidth="1000000" audioSamplingRate="96000"><BaseURL>https://audio.test/$id/</BaseURL>
        <SegmentTemplate timescale="1" duration="15" startNumber="1" initialization="init.mp4"
            media="seg${'$'}Number${'$'}.m4s"/></Representation></AdaptationSet></Period></MPD>"""

    /** A song whose stream the app knows already, so that no request leaves the test. */
    private fun song(number: Int): Track {
        val id = "played-$number"
        val stream = StreamInfo(
            dashManifest = manifest(id),
            mimeType = MimeTypes.APPLICATION_MPD,
            codec = "flac",
            quality = "HI_RES_LOSSLESS"
        )
        app.sources.saveOffline(id, stream)
        return Track(id, "Song $number", "Artist", localUri = "opentune-offline:$id")
    }

    /** The source of a song that the player prepared, which it keeps until [release]. */
    private inner class Prepared(track: Track) : MediaSource.MediaSourceCaller {
        private val source = ResolvingSource(app, unresolvedItem(track))
        private var timeline: Timeline? = null
        val lengthMs get() = timeline?.getWindow(0, Timeline.Window())?.durationMs

        init {
            val bandwidth = DefaultBandwidthMeter.getSingletonInstance(app)
            source.prepareSource(this, PlayerId.UNSET, bandwidth)
            val end = System.nanoTime() + WAIT_NS
            while (timeline == null && System.nanoTime() < end) {
                shadowOf(Looper.getMainLooper()).idle()
                source.maybeThrowSourceInfoRefreshError()
                Thread.sleep(1)
            }
        }

        override fun onSourceInfoRefreshed(source: MediaSource, timeline: Timeline) {
            this.timeline = timeline
        }

        fun release() = source.releaseSource(this)
    }

    private fun loaderThreads() = Thread.getAllStackTraces().keys.filter {
        it.isAlive && it.name.startsWith("ExoPlayer:Loader")
    }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun aSongThatIsReadyHoldsNoThread() {
        val before = loaderThreads().size
        val songs = List(5) { Prepared(song(it)) }
        assertEquals(List(5) { 30_000L }, songs.map { it.lengthMs })
        val held = loaderThreads().size - before
        songs.forEach(Prepared::release)
        assertEquals("Threads of five songs", 0, held)
    }

    private companion object {
        const val WAIT_NS = 10_000_000_000L
    }
}
