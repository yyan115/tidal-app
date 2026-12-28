package io.github.yyan115.opentune

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OpenTuneSourceFactory
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.FileNotFoundException
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * The player keeps the source of every song of its queue that it played. These tests play many
 * songs through the sources of one player, as a long queue does, and count what stays of them: the
 * sources of the streams and the addresses of the songs.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LetGoSongsTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val factory by lazy { OpenTuneSourceFactory(app) }

    /** The requests that left the app, none of which reaches a server. */
    private val requests = CopyOnWriteArrayList<String>()

    @Before fun answerNothing() {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request().url.toString()
            throw UnknownHostException("No address: ${chain.request().url.host}")
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
    }

    private fun manifest(id: String, seconds: Int) = """<?xml version="1.0"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"
            mediaPresentationDuration="PT${seconds}S" minBufferTime="PT1S"
            profiles="urn:mpeg:dash:profile:isoff-live:2011"><Period>
        <AdaptationSet mimeType="audio/mp4"><Representation id="1" codecs="flac"
            bandwidth="1000000" audioSamplingRate="96000"><BaseURL>https://audio.test/$id/</BaseURL>
        <SegmentTemplate timescale="1" duration="15" startNumber="1" initialization="init.mp4"
            media="seg${'$'}Number${'$'}.m4s"/></Representation></AdaptationSet></Period></MPD>"""

    /** A stream of $seconds that the app knows already, so that no request leaves the test. */
    private fun stream(id: String, seconds: Int = 30) = StreamInfo(
        dashManifest = manifest(id, seconds),
        mimeType = MimeTypes.APPLICATION_MPD,
        codec = "flac",
        quality = "HI_RES_LOSSLESS"
    )

    private fun song(number: Int): Track {
        val id = "let-go-$number"
        app.sources.saveOffline(id, stream(id))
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

    /** What the tests of a queue count: the source and the address of each song, held weakly. */
    private val children = mutableListOf<WeakReference<Any>>()
    private val addresses = mutableListOf<WeakReference<Any>>()

    /** The items and manifests of every timeline that a source gave the player. */
    private val published = mutableListOf<Pair<Any?, String?>>()

    /** The source of a song, which the player keeps until the song leaves the queue. */
    private inner class Source(private val track: Track) : MediaSource.MediaSourceCaller {
        val source = factory.createMediaSource(unresolvedItem(track))
        private var timeline: Timeline? = null

        /** The periods that read the song, the oldest first. */
        private val reading = mutableListOf<MediaPeriod>()
        val lengthMs get() = timeline?.getWindow(0, Timeline.Window())?.durationMs

        /** The source of the player library, or null once the song has let it go. */
        val child get() = ReflectionHelpers.getField<MediaSource?>(source, "child")

        /** The loads of the song that failed. */
        var failedLoads = 0
            private set

        init {
            source.addEventListener(
                Handler(Looper.getMainLooper()),
                object : MediaSourceEventListener {
                    override fun onLoadError(
                        windowIndex: Int,
                        mediaPeriodId: MediaSource.MediaPeriodId?,
                        loadEventInfo: LoadEventInfo,
                        mediaLoadData: MediaLoadData,
                        error: IOException,
                        wasCanceled: Boolean
                    ) {
                        failedLoads++
                    }
                }
            )
            prepare()
        }

        private fun prepare() {
            val bandwidth = DefaultBandwidthMeter.getSingletonInstance(app)
            source.prepareSource(this, PlayerId.UNSET, bandwidth)
        }

        /** The player releases the source and prepares it again before the song is resolved. */
        fun restartAtOnce() {
            source.releaseSource(this)
            prepare()
        }

        fun waitForTheSong() = assertTrue(
            "The player knows ${track.title}",
            waitFor {
                if (timeline == null) source.maybeThrowSourceInfoRefreshError()
                timeline != null
            }
        )

        /** Asks for a period and gives it up at once, as a listener who skips on does. */
        fun leaveAtOnce() {
            val id = MediaSource.MediaPeriodId(checkNotNull(timeline).getUidOfPeriod(0))
            val period = source.createPeriod(id, DefaultAllocator(true, SEGMENT), 0)
            source.releasePeriod(period)
        }

        private var seen = false
        val items = mutableListOf<MediaItem>()

        override fun onSourceInfoRefreshed(source: MediaSource, timeline: Timeline) {
            this.timeline = timeline
            val window = timeline.getWindow(0, Timeline.Window())
            items.add(window.mediaItem)
            published.add(window.manifest to window.mediaItem.localConfiguration?.uri?.scheme)
        }

        /** Keeps a weak hold on the source that was made of the stream of the song. */
        private fun remember() {
            if (seen) return
            seen = true
            val child = checkNotNull(ReflectionHelpers.getField<MediaSource?>(source, "child"))
            children.add(WeakReference(child))
            child.mediaItem.localConfiguration?.let { addresses.add(WeakReference(it.uri)) }
        }

        /** Loads the sound of the song, as the player does before the song plays. */
        fun load() {
            waitForTheSong()
            val number = reading.size.toLong()
            val id = MediaSource.MediaPeriodId(checkNotNull(timeline).getUidOfPeriod(0), number)
            val allocator = DefaultAllocator(true, SEGMENT)
            val loading = source.createPeriod(id, allocator, 0).also { reading.add(it) }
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
            assertTrue(
                "${track.title} has no sound",
                waitFor {
                    loading.maybeThrowPrepareError()
                    ready
                }
            )
            loading.selectTracks(
                arrayOf(FixedTrackSelection(loading.trackGroups[0], 0)),
                BooleanArray(1),
                arrayOfNulls<SampleStream>(1),
                BooleanArray(1),
                0
            )
            loading.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0).build())
            remember()
        }

        /** A period of the song is over, and the player keeps its source. */
        fun end() {
            reading.removeFirstOrNull()?.let(source::releasePeriod)
        }

        fun release() = source.releaseSource(this)
    }

    /** $count songs that played one after the other, whose sources the player still keeps. */
    private fun played(count: Int, track: (Int) -> Track = ::song): List<Source> =
        List(count) { number ->
            Source(track(number)).also {
                it.load()
                it.end()
            }
        }

    /** How many of $held are still in memory, after the collector had time to take the others. */
    private fun kept(held: List<WeakReference<Any>>, expected: Int): Int {
        // The thread that loaded a song lets it go a moment after the source. The number is
        // compared by the caller, also when the time is over.
        val _ = waitFor {
            System.gc()
            held.count { it.get() != null } <= expected
        }
        return held.count { it.get() != null }
    }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun onlyTheAddressesOfTheStreamsThatPlayedLastStay() {
        val songs = played(SONGS)
        assertEquals(SONGS, addresses.size)
        assertEquals("Manifests in addresses", WHOLE + KNOWN, kept(addresses, WHOLE + KNOWN))
        songs.forEach(Source::release)
    }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun thePlayerIsGivenNoManifestAndNoAddressThatHoldsOne() {
        val songs = played(2)
        assertEquals(setOf(null to "opentune"), published.toSet())
        songs.forEach(Source::release)
    }

    // Fixes: Memory growing with every song that played in a queue
    // Fixes the kind (table): Memory growing with every song that played in a queue
    @Test fun onlyTheSongsThatPlayedLastKeepTheirSourceWhateverTheyAre() {
        val tone = Songs(folder.root, count = 1, seconds = 1).let { it.file(it.tracks[0].id) }
        val address = Uri.fromFile(tone).toString()
        val file = StreamInfo(
            uri = address,
            mimeType = MimeTypes.AUDIO_WAV,
            codec = "wav",
            quality = "LOSSLESS"
        )
        val kinds = mapOf(
            "stream in parts" to ::song,
            "stream that is one file" to { number: Int ->
                val id = "one-file-$number"
                app.sources.saveOffline(id, file)
                Track(id, "Song $number", "Artist", localUri = "opentune-offline:$id")
            },
            "file on the phone" to { number: Int ->
                Track("file-$number", "Song $number", "Artist", localUri = address)
            }
        )
        val held = kinds.mapValues { (_, track) ->
            children.clear()
            val songs = played(SONGS, track)
            val count = kept(children, WHOLE)
            songs.forEach(Source::release)
            count
        }
        assertEquals("Sources of $SONGS songs in memory", kinds.mapValues { WHOLE }, held)
    }

    @Test fun aSongThatLetItsSourceGoPlaysAgainWithoutAskingForItsStream() {
        val songs = played(WHOLE + 2)
        // A stream that was asked for again would be twice as long.
        app.sources.saveOffline("let-go-0", stream("let-go-0", seconds = 60))
        songs[0].load()
        assertEquals(30_000L, songs[0].lengthMs)
        songs.forEach(Source::release)
    }

    @Test fun aSongThatAPeriodReadsKeepsItsSource() {
        val song = Source(song(PLAYING)).also { it.load() }
        val others = played(WHOLE + 2)
        assertNotNull("The source of the song that is read", song.child)
        song.end()
        song.release()
        others.forEach(Source::release)
    }

    @Test fun aSongThatASecondPeriodReadsKeepsItsSource() {
        val song = Source(song(PLAYING)).also {
            it.load()
            it.load()
            it.end()
        }
        val others = played(WHOLE + 2)
        assertNotNull("The source of the song that is still read", song.child)
        song.end()
        song.release()
        others.forEach(Source::release)
    }

    @Test fun aDownloadThatIsMadeAgainStillReadsNoServer() {
        // The parts of the song are on a server, and the download holds none of them.
        val download = Source(song(PLAYING))
        download.load()
        assertTrue("The load fails", waitFor { download.failedLoads > 0 })
        download.end()
        val others = played(WHOLE + 2)
        assertNull("The source of the download was let go", download.child)
        requests.clear()
        val failed = download.failedLoads
        download.load()
        assertTrue("The load ends", waitFor { download.failedLoads > failed || requests.size > 0 })
        assertEquals("Requests to a server", emptyList<String>(), requests.toList())
        download.end()
        download.release()
        others.forEach(Source::release)
    }

    @Test fun aSongThatFailedToResolveIsTriedAgainWithoutItsOldFailure() {
        val songs = played(WHOLE + KNOWN + 2)
        check(app.sources.offlineFile("let-go-0").delete())
        assertThrows(IOException::class.java) { songs[0].load() }
        songs[0].end()
        app.sources.saveOffline("let-go-0", stream("let-go-0"))
        songs[0].load()
        songs[0].end()
        songs.forEach(Source::release)
    }

    @Test fun aSongThatIsLeftWhileItResolvesGetsNoPeriodAfterwards() {
        val songs = played(WHOLE + KNOWN + 2)
        songs[0].leaveAtOnce()
        assertTrue("The song is resolved", waitFor { songs[0].child != null })
        val child = checkNotNull(songs[0].child)
        assertEquals(0, ReflectionHelpers.getField<SparseArray<*>>(child, "periodsById").size())
        songs.forEach(Source::release)
    }

    @Test fun aSongThatIsPreparedAgainBeforeItResolvedStillResolves() {
        val song = Source(song(PLAYING))
        song.restartAtOnce()
        song.waitForTheSong()
        song.release()
    }

    @Test fun aSourceThatThePlayerReleasedIsNotKept() {
        assertEquals("Released sources in memory", 0, kept(releasedSources(), 0))
    }

    /** Weak holds on the sources of songs that played and whose sources the player released. */
    private fun releasedSources(): List<WeakReference<Any>> = played(SONGS).map {
        it.release()
        WeakReference<Any>(it.source)
    }

    @Test fun aSongThatIsMadeAgainKeepsTheItemThatThePlayerHolds() {
        val songs = played(WHOLE + 2)
        songs[0].load()
        assertEquals("Timelines of the song", 2, songs[0].items.size)
        assertSame(songs[0].items[0], songs[0].items[1])
        songs[0].end()
        songs.forEach(Source::release)
    }

    @Test fun aSongWhoseStreamWasForgottenIsAskedForAgain() {
        val songs = played(WHOLE + KNOWN + 2)
        app.sources.saveOffline("let-go-0", stream("let-go-0", seconds = 60))
        songs[0].load()
        assertEquals(60_000L, songs[0].lengthMs)
        songs[0].end()
        songs.forEach(Source::release)
    }

    @Test fun aForgottenSongThatCannotBeResolvedSaysWhy() {
        val songs = played(WHOLE + KNOWN + 2)
        check(app.sources.offlineFile("let-go-0").delete())
        val failure = assertThrows(IOException::class.java) { songs[0].load() }
        assertTrue("${failure.cause}", failure.cause is FileNotFoundException)
        songs[0].end()
        songs.forEach(Source::release)
    }

    private companion object {
        const val WAIT_NS = 10_000_000_000L

        /** The songs that keep their source, and those before them that keep their address. */
        const val WHOLE = 5
        const val KNOWN = 30
        const val SONGS = 50

        /** A song beside the songs that [played] makes. */
        const val PLAYING = 100
        const val SEGMENT = C.DEFAULT_BUFFER_SEGMENT_SIZE
    }
}
