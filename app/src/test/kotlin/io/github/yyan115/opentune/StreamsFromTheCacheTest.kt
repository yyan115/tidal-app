package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.test.utils.FakeRenderer
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OpenTuneSourceFactory
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.File
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/**
 * The player of the app plays a long queue of streams from a TIDAL that the test answers. A song
 * far back, or in a second round of the queue, plays again from the cache of the streams without a
 * request, as long as all of its stream is there.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StreamsFromTheCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val clock = PlayerClock()
    private val net = FakeNet()
    private lateinit var player: ExoPlayer

    @Before fun buildPlayer() {
        val http = OkHttpClient.Builder().addInterceptor(net).build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                signedIn(),
                http,
                apiBase = "https://api.example.test/v1/"
            )
        )
        val renderers = RenderersFactory { _, _, _, _, _ ->
            arrayOf(FakeRenderer(C.TRACK_TYPE_AUDIO))
        }
        player = buildOpenTunePlayer(app, renderers, OpenTuneSourceFactory(app), clock.fake)
    }

    @After fun releasePlayer() {
        player.release()
        app.replaceTidal(null)
    }

    private fun signedIn() = object : SessionStore {
        private val session =
            Session("access", "refresh", System.currentTimeMillis() + 86_400_000, "9", "US")

        override fun read() = session

        override fun write(session: Session) = Unit

        override fun clear() = Unit
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + WAIT_NS
        player.handleCommands()
        while (!done()) {
            check(System.nanoTime() < end) { "$what: ${player.playerError?.cause}" }
            clock.fake.advanceTime(STEP_MS)
            player.handleCommands()
            Thread.sleep(1)
        }
    }

    private fun id(song: Int) = "${FIRST_ID + song}"

    private fun queue(songs: Int) {
        player.setMediaItems(
            List(songs) { unresolvedItem(Track(id(it), "Song $it", "Artist")) }
        )
        player.prepare()
    }

    /** Goes to [song] and waits until the player has read all of it. */
    private fun read(song: Int) {
        player.seekTo(song, 0)
        until("Song $song is not read") {
            player.currentMediaItemIndex == song && player.playbackState == Player.STATE_READY &&
                player.duration != C.TIME_UNSET && player.bufferedPosition >= player.duration
        }
    }

    /** The listener hears every song of the queue, one after the other. */
    private fun readAll(songs: Int) = repeat(songs, ::read)

    /**
     * The listener hears the first [whole] songs of the queue and the last one, and skips through
     * the others, so that the player gets each of them ready and lets the earlier ones go. The
     * player loads the song after the one that plays, so the second one is whole in every test.
     */
    private fun goThrough(whole: Int = 2) {
        readAll(whole)
        for (song in whole until SONGS - 1) {
            player.seekTo(song, 0)
            until("Song $song does not get ready") {
                player.currentMediaItemIndex == song && player.playbackState == Player.STATE_READY
            }
        }
        read(SONGS - 1)
    }

    /** Goes back to [song] at [atMs] and hears it go on from there. */
    private fun hear(song: Int, atMs: Long = 1_000) {
        player.seekTo(song, atMs)
        player.play()
        until("Song $song does not play") {
            player.currentMediaItemIndex == song && player.currentPosition > atMs + HEARD_MS
        }
        player.pause()
        assertNull(player.playerError)
    }

    private fun askedFor(song: Int) =
        net.requests.count { it == "/v1/tracks/${id(song)}/playbackinfopostpaywall" }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun aSongFarBackPlaysWithoutTheNetworkAndKeepsItsSound() {
        for (kind in Kind.entries) {
            net.kind = kind
            net.online = true
            app.sources.clearStreamingCache()
            queue(SONGS)
            goThrough()
            // The app knows the gains of the songs used last only, and a long queue has many more.
            val other = io.github.yyan115.opentune.core.StreamInfo(
                uri = "https://audio.example.test/other",
                mimeType = "audio/wav",
                codec = "wav",
                quality = "LOSSLESS"
            )
            repeat(OTHERS) {
                val _ = app.sources.item(Track("other-$it", "Other", "Artist"), other)
            }
            assertNull("$kind", app.sources.gains(id(0)))
            net.online = false
            net.requests.clear()
            hear(0)
            // The player looks ahead to the songs after it, and the listener skipped those.
            assertEquals("$kind", emptyList<String>(), net.requests.filter { id(0) in it })
            assertEquals("$kind", TRACK_GAIN, app.sources.gains(id(0))?.track)
            assertNotNull("$kind", app.sources.quality(id(0)))
        }
    }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun aSecondRoundOfALongQueuePlaysWithoutTheNetwork() {
        player.repeatMode = Player.REPEAT_MODE_ALL
        queue(SONGS)
        readAll(SONGS)
        net.online = false
        net.requests.clear()
        player.seekTo(SONGS - 1, player.duration - 500)
        player.play()
        until("The queue does not start again") {
            player.currentMediaItemIndex == 0 && player.currentPosition > HEARD_MS
        }
        player.pause()
        goThrough()
        hear(SONGS / 2)
        assertEquals(emptyList<String>(), net.requests.toList())
    }

    @Test fun inOfflineModeASongFarBackPlaysFromTheCache() {
        queue(SONGS)
        goThrough(whole = 3)
        app.settings.update { it.copy(offline = true) }
        net.requests.clear()
        hear(0)
        hear(1)
        assertEquals(emptyList<String>(), net.requests.toList())
    }

    @Test fun aSongPlayedFromItsRecordCanBeSoughtInAndHasItsGains() {
        queue(SONGS)
        goThrough()
        val other = io.github.yyan115.opentune.core.StreamInfo(
            uri = "https://audio.example.test/other",
            mimeType = "audio/wav",
            codec = "wav",
            quality = "LOSSLESS"
        )
        repeat(OTHERS) {
            val _ = app.sources.item(Track("other-$it", "Other", "Artist"), other)
        }
        val told = mutableListOf<String>()
        app.sources.onGains = { told += it }
        hear(0)
        assertTrue("The song cannot be sought in", player.isCurrentMediaItemSeekable)
        assertEquals("Album gain", ALBUM_GAIN, app.sources.gains(id(0))?.album)
        assertTrue("The service hears of the gains", id(0) in told)
    }

    @Test fun inOfflineModeASongFromItsRecordPlaysAgainAfterOtherSongs() {
        queue(SONGS)
        goThrough(whole = OTHERS_HEARD + 2)
        app.settings.update { it.copy(offline = true) }
        hear(0)
        // Enough songs for the player to let the source of the first one go once more.
        for (song in 1..OTHERS_HEARD) hear(song)
        hear(0)
    }

    /** Takes the last part of the stream of the first song out of the cache. */
    private fun loseTheEndOfTheFirstSong() {
        app.sources.streamingCache.removeResource("${net.audio(id(0))}seg2.m4s")
    }

    @Test fun withoutANetworkTheCachedPartOfASongFarBackStillPlays() {
        queue(SONGS)
        goThrough()
        loseTheEndOfTheFirstSong()
        net.online = false
        net.requests.clear()
        hear(0, atMs = 0)
        assertEquals("One try to reach TIDAL", 1, askedFor(0))
    }

    @Test fun inOfflineModeTheCachedPartOfASongFarBackStillPlays() {
        queue(SONGS)
        goThrough()
        loseTheEndOfTheFirstSong()
        app.settings.update { it.copy(offline = true) }
        net.requests.clear()
        hear(0, atMs = 0)
        assertEquals(emptyList<String>(), net.requests.toList())
    }

    @Test fun whileTidalIsBusyTheCachedPartOfASongFarBackStillPlays() {
        queue(SONGS)
        goThrough()
        loseTheEndOfTheFirstSong()
        net.busy = true
        hear(0, atMs = 0)
    }

    @Test fun aSongFarBackThatLeftTheCacheFailsWithoutANetwork() {
        queue(SONGS)
        goThrough()
        app.sources.streamingCache.keys.filter { it.startsWith(net.audio(id(0))) }
            .forEach(app.sources.streamingCache::removeResource)
        net.online = false
        player.seekTo(0, 0)
        player.play()
        until("The song reports no error") { player.playerError != null }
    }

    /** What takes a part of the stream of the first song away before it plays again. */
    private val losses = mapOf<String, () -> Unit>(
        "a segment left the cache" to { loseTheEndOfTheFirstSong() },
        "the cache was cleared" to { app.sources.clearStreamingCache() },
        "the record is damaged" to {
            File(app.cacheDir, "stream_records").listFiles()!!.forEach { it.writeText("{") }
        }
    )

    @Test fun aSongThatIsNotWholeInTheCacheIsAskedForAgain() {
        for ((loss, take) in losses) {
            app.sources.clearStreamingCache()
            net.requests.clear()
            queue(SONGS)
            goThrough()
            assertEquals(loss, 1, askedFor(0))
            take()
            hear(0)
            assertEquals(loss, 2, askedFor(0))
        }
    }

    /** The two kinds of stream that TIDAL answers with. */
    private enum class Kind { PARTS, ONE_FILE }

    /**
     * TIDAL and the audio of the songs, answered inside the HTTP client of the app. Without the
     * network every request fails, and it is in [requests] all the same.
     */
    private inner class FakeNet : Interceptor {
        @Volatile var online = true

        @Volatile var busy = false

        @Volatile var kind = Kind.PARTS
        val requests = CopyOnWriteArrayList<String>()
        private val stream =
            FlacStream(File("src/androidTest/assets/night-walk.flac").readBytes())
        private val tone by lazy {
            Songs(folder.newFolder("tone"), count = 1, seconds = SECONDS)
                .let { it.file(it.tracks[0].id).readBytes() }
        }

        fun audio(id: String) = "https://audio.example.test/$id/"

        private fun answer(id: String): String {
            val answer = JSONObject().put("assetPresentation", "FULL")
                .put("audioQuality", "LOSSLESS").put("trackReplayGain", TRACK_GAIN)
                .put("albumReplayGain", ALBUM_GAIN)
            val manifest = if (kind == Kind.PARTS) {
                answer.put("manifestMimeType", "application/dash+xml")
                stream.manifest(audio(id))
            } else {
                answer.put("manifestMimeType", "application/vnd.tidal.bts")
                JSONObject().put("mimeType", "audio/wav").put("codecs", "flac")
                    .put("urls", JSONArray().put("${audio(id)}song.wav")).toString()
            }
            return answer.put(
                "manifest",
                Base64.getEncoder().encodeToString(manifest.toByteArray())
            )
                .toString()
        }

        private fun file(name: String): ByteArray? =
            if (name == "song.wav") tone else stream.files()[name]

        override fun intercept(chain: Interceptor.Chain): Response {
            val url = chain.request().url
            requests += url.encodedPath
            if (!online) throw UnknownHostException("No address: ${url.host}")
            val made = Response.Builder().request(chain.request())
                .protocol(Protocol.HTTP_1_1).message("")
            if (url.encodedPath.endsWith("playbackinfopostpaywall")) {
                if (busy) return made.code(503).body("".toResponseBody()).build()
                val body = answer(url.pathSegments[2])
                return made.code(200).body(body.toResponseBody()).build()
            }
            val bytes = file(url.pathSegments.last())
                ?: return made.code(404).body("".toResponseBody()).build()
            val from = chain.request().header("Range")?.removePrefix("bytes=")
                ?.substringBefore('-')?.toInt() ?: 0
            return made.code(if (from == 0) 200 else 206)
                .header("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
                .body(bytes.copyOfRange(from, bytes.size).toResponseBody())
                .build()
        }
    }

    // Fixes: Streamed songs not playing when the storage of the phone is full
    // Fixes the kind (table): Streamed songs not playing when the storage of the phone is full
    @Test fun aStreamPlaysWhenTheStorageTakesNothingMore() {
        app.sources.clearStreamingCache()
        // A file in the place of the folder of the cache: no file can be made in it, as on a full
        // storage, and the answer of Android is the same.
        val cache = File(app.cacheDir, "streaming_audio")
        assertTrue(cache.deleteRecursively())
        cache.writeText("")
        for (kind in Kind.entries) {
            net.kind = kind
            queue(2)
            hear(0, 0)
            read(1)
            hear(1)
        }
    }

    private companion object {
        const val FIRST_ID = 7_300_000

        /** More songs than the player keeps the source or the address of. */
        const val SONGS = 42

        /** More songs than the app knows the gains of. */
        const val OTHERS = 100
        const val TRACK_GAIN = -7.5
        const val ALBUM_GAIN = -3.0

        /** More songs than the player keeps the source of. */
        const val OTHERS_HEARD = 8
        const val SECONDS = 3
        const val HEARD_MS = 300L
        const val WAIT_NS = 20_000_000_000L
        const val STEP_MS = 10L
    }
}
