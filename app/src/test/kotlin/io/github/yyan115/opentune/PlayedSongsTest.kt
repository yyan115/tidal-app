package io.github.yyan115.opentune

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OpenTuneSourceFactory
import io.github.yyan115.opentune.playback.unresolvedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun manifest(id: String) = """<?xml version="1.0"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT30S"
            minBufferTime="PT1S" profiles="urn:mpeg:dash:profile:isoff-live:2011"><Period>
        <AdaptationSet mimeType="audio/mp4"><Representation id="1" codecs="flac"
            bandwidth="1000000" audioSamplingRate="96000"><BaseURL>https://audio.test/$id/</BaseURL>
        <SegmentTemplate timescale="1" duration="15" startNumber="1" initialization="init.mp4"
            media="seg${'$'}Number${'$'}.m4s"/></Representation></AdaptationSet></Period></MPD>"""

    private fun parts(number: Int) = StreamInfo(
        dashManifest = manifest("played-$number"),
        mimeType = MimeTypes.APPLICATION_MPD,
        codec = "flac",
        quality = "HI_RES_LOSSLESS"
    )

    /** A song whose stream the app knows already, so that no request leaves the test. */
    private fun song(number: Int, stream: StreamInfo = parts(number)): Track {
        val id = "played-$number"
        app.sources.saveOffline(id, stream)
        return Track(id, "Song $number", "Artist", localUri = "opentune-offline:$id")
    }

    /** Lets the main thread do its work until it is [done], or until the time is over. */
    private fun waitFor(done: () -> Boolean): Boolean {
        val end = System.nanoTime() + WAIT_NS
        while (!done()) {
            if (System.nanoTime() > end) return false
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        return true
    }

    /** The source of a song that the player prepared, which it keeps until [release]. */
    private inner class Prepared(track: Track) : MediaSource.MediaSourceCaller {
        private val source = OpenTuneSourceFactory(app).createMediaSource(unresolvedItem(track))
        private var timeline: Timeline? = null
        private var period: MediaPeriod? = null
        val lengthMs get() = timeline?.getWindow(0, Timeline.Window())?.durationMs

        init {
            val bandwidth = DefaultBandwidthMeter.getSingletonInstance(app)
            source.prepareSource(this, PlayerId.UNSET, bandwidth)
            val prepared = waitFor {
                source.maybeThrowSourceInfoRefreshError()
                timeline != null
            }
            assertTrue("The player prepared ${track.title}", prepared)
        }

        override fun onSourceInfoRefreshed(source: MediaSource, timeline: Timeline) {
            this.timeline = timeline
        }

        /** Loads the sound of the song, as the player does before the song plays. */
        fun load() {
            val id = MediaSource.MediaPeriodId(checkNotNull(timeline).getUidOfPeriod(0))
            val allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
            val loading = source.createPeriod(id, allocator, 0).also { period = it }
            var ready = false
            loading.prepare(
                object : MediaPeriod.Callback {
                    override fun onPrepared(mediaPeriod: MediaPeriod) {
                        ready = true
                    }

                    override fun onContinueLoadingRequested(source: MediaPeriod) = Unit
                },
                0
            )
            assertTrue("The song has no sound", waitFor { ready })
            loading.selectTracks(
                arrayOf(FixedTrackSelection(loading.trackGroups[0], 0)),
                BooleanArray(1),
                arrayOfNulls<SampleStream>(1),
                BooleanArray(1),
                0
            )
            loading.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0).build())
        }

        /** The song is over, and the player keeps its source. */
        fun end() {
            period?.let(source::releasePeriod)
            period = null
        }

        fun release() = source.releaseSource(this)
    }

    private fun loaderThreads(): Set<Thread> = Thread.getAllStackTraces().keys.filter {
        it.isAlive && it.name.startsWith("ExoPlayer:Loader")
    }.toSet()

    /**
     * The threads that the songs hold together: when they are ready, while they load, and after
     * they are over. A thread ends a moment after the player lets it go, so each number has a
     * while to become what it should be.
     */
    private fun threadsOf(tracks: List<Track>): List<Int> {
        val before = loaderThreads()
        fun held(expected: Int): Int {
            // The caller compares the number, also when the time is over.
            val _ = waitFor { (loaderThreads() - before).size == expected }
            return (loaderThreads() - before).size
        }
        val songs = tracks.map { Prepared(it) }
        val ready = held(0)
        songs.forEach(Prepared::load)
        val loading = held(songs.size)
        songs.forEach(Prepared::end)
        val over = held(0)
        songs.forEach(Prepared::release)
        return listOf(ready, loading, over)
    }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun aSongThatIsReadyHoldsNoThread() {
        val before = loaderThreads()
        val songs = List(5) { Prepared(song(it)) }
        assertEquals(List(5) { 30_000L }, songs.map { it.lengthMs })
        val held = (loaderThreads() - before).size
        songs.forEach(Prepared::release)
        assertEquals("Threads of five songs", 0, held)
    }

    // Fixes: Memory growing with every song that played in a queue
    // Fixes the kind (table): Memory growing with every song that played in a queue
    @Test fun aSongOfEveryKindHoldsAThreadOnlyWhileItLoads() {
        val tone = Songs(folder.root, count = 1, seconds = 1).let { it.file(it.tracks[0].id) }
        val address = Uri.fromFile(tone).toString()
        val file = StreamInfo(
            uri = address,
            mimeType = MimeTypes.AUDIO_WAV,
            codec = "wav",
            quality = "LOSSLESS"
        )
        val kinds = mapOf(
            "stream in parts" to { number: Int -> song(number) },
            "stream that is one file" to { number: Int -> song(number, file) },
            "file on the phone" to { number: Int ->
                Track("file-$number", "Song $number", "Artist", localUri = address)
            }
        )
        val held = kinds.mapValues { (_, track) -> threadsOf(List(3, track)) }
        assertEquals("Threads of three songs", kinds.mapValues { listOf(0, 3, 0) }, held)
    }

    private companion object {
        const val WAIT_NS = 10_000_000_000L
    }
}
