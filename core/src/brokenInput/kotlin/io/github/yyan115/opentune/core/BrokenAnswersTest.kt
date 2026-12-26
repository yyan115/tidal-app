package io.github.yyan115.opentune.core

import io.kotest.property.Arb
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Test

/**
 * Answers of TIDAL that are nearly right. Whatever the service sends, each request of the client
 * gives a result or a clean error, and it ends. The answers start from real ones, see
 * LiveShapesTest, and the test runs on the PC and on Android, which reads JSON with code of its
 * own.
 */
class BrokenAnswersTest {
    private val json = "application/json".toMediaType()
    private var answer = "{}"
    private var token = "{}"
    private var requests = 0

    private val http = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            // A list that never ends is found by the number of its requests.
            check(++requests <= MAX_REQUESTS) { "The client asked $requests times for one list" }
            val body = if (chain.request().url.encodedPath.endsWith("/token")) token else answer
            Response.Builder().request(chain.request()).protocol(
                Protocol.HTTP_1_1
            ).code(200).message("OK").body(body.toResponseBody(json)).build()
        }
    ).build()

    private class Sessions(var session: Session?) : SessionStore {
        override fun read() = session
        override fun write(session: Session) {
            this.session = session
        }
        override fun clear() {
            session = null
        }
    }

    private fun client(expiresAt: Long = Long.MAX_VALUE) = TidalClient({
        ClientIdentity("id", "secret")
    }, Sessions(Session("access", "refresh", expiresAt, "1", "US")), http)

    private fun fixture(name: String): Any? = Broken.tree(
        JSONObject(checkNotNull(javaClass.getResource("/fixtures/$name")) { name }.readText())
    )

    private fun inside(tree: Any?, vararg path: Any): Any? = path.fold(tree) { value, step ->
        if (step is Int) (value as List<*>)[step] else (value as Map<*, *>)[step]
    }

    private fun broken(
        times: Int,
        real: Any?,
        vararg reads: Pair<String, suspend (TidalClient) -> Any?>
    ) = runBlocking<Unit> {
        checkAll(Generated.cases(times), Broken.answers(real)) { text ->
            answer = text
            for ((name, read) in reads) {
                requests = 0
                Broken.readOrRefuse({ "$name: $text" }) { withTimeout(20_000) { read(client()) } }
            }
        }
    }

    private val album = Release("1", "Album", "Artist")

    @Test fun search() = broken(
        3_000,
        fixture("live/search.json"),
        "search" to { it.search("words") }
    )

    @Test fun savedTracks() = broken(
        3_000,
        fixture("live/favorites.json"),
        "all saved tracks" to { it.allFavorites() },
        "probe" to { it.probeLibrary() },
        "radio" to { it.trackRadio("1") }
    )

    @Test fun songsOfAlbumsMixesAndPlaylists() = broken(
        3_000,
        inside(fixture("live/search.json"), "tracks"),
        "album" to { it.allTracks(album) },
        "playlist" to { it.allTracks(album.copy(type = ReleaseType.PLAYLIST)) },
        "mix" to { it.mixTracks("1") },
        "top tracks" to { it.artistTopTracks("1") }
    )

    @Test fun albumsAndArtists() = broken(
        3_000,
        inside(fixture("live/search.json"), "albums"),
        "albums" to { it.allFavoriteAlbums() },
        "playlists" to { it.allPlaylists() },
        "albums of an artist" to {
            it.artistAlbums("1")
        },
        "artists" to { it.followedArtists() }
    )

    @Test fun oneSongOrRelease() = broken(
        3_000,
        inside(fixture("live/search.json"), "tracks", "items", 0),
        "track" to { it.track("1") },
        "album" to { it.release(ReleaseType.ALBUM, "1") },
        "artist" to { it.release(ReleaseType.ARTIST, "1") },
        "playlist" to { it.release(ReleaseType.PLAYLIST, "1") },
        "video" to { it.release(ReleaseType.VIDEO, "1") }
    )

    @Test fun pages() {
        for (page in listOf(
            "live/home.json",
            "live/album.json",
            "mix.json",
            "explore.json",
            "artist.json"
        )) {
            broken(1_000, fixture(page), page to { it.page("pages/any") })
        }
    }

    @Test fun playlistFolders() = broken(
        3_000,
        mapOf(
            "lastModifiedAt" to "2020-01-02T03:04:05.678+0000",
            "cursor" to "abc",
            "items" to listOf(
                mapOf(
                    "trn" to "trn:folder:7",
                    "itemType" to "FOLDER",
                    "name" to "Evenings",
                    "data" to mapOf("id" to "7", "name" to "Evenings", "totalNumberOfItems" to 3)
                ),
                mapOf(
                    "trn" to "trn:playlist:8",
                    "itemType" to "PLAYLIST",
                    "name" to "Walks",
                    "data" to
                        mapOf(
                            "uuid" to "8",
                            "title" to "Walks",
                            "creator" to mapOf("id" to 1, "name" to "Ana"),
                            "squareImage" to "a-b"
                        )
                )
            )
        ),
        "folder" to { it.playlistFolder() }
    )

    @Test fun lyricsAndCredits() {
        broken(
            3_000,
            mapOf(
                "trackId" to 1,
                "lyricsProvider" to "Provider",
                "lyrics" to "One\nTwo",
                "subtitles" to "[00:12.34] One\n[01:02.5] Two\n[99:59:999][00:01] Three",
                "isRightToLeft" to false
            ),
            "lyrics" to { it.lyrics("1") }
        )
        broken(
            3_000,
            mapOf(
                "items" to
                    listOf(
                        mapOf(
                            "type" to "Producer",
                            "contributors" to
                                listOf(mapOf("name" to "Ana", "id" to 5), mapOf("name" to "Ben"))
                        )
                    )
            ),
            "credits" to { it.credits("track", "1") }
        )
    }

    private fun base64(text: String) =
        java.util.Base64.getEncoder().encodeToString(text.toByteArray())

    private fun playback(type: String, manifest: String) = mapOf(
        "trackId" to 1,
        "assetPresentation" to "FULL", "audioMode" to "STEREO", "audioQuality" to "HI_RES_LOSSLESS",
        "manifestMimeType" to type, "manifest" to base64(manifest), "albumReplayGain" to -9.1,
        "albumPeakAmplitude" to 0.98, "trackReplayGain" to -8.4, "trackPeakAmplitude" to 0.97,
        "bitDepth" to 24, "sampleRate" to 96000
    )

    private val direct = mapOf(
        "mimeType" to "audio/flac",
        "codecs" to "flac",
        "encryptionType" to "NONE",
        "urls" to listOf("https://audio.example/1.flac")
    )
    private val dash =
        """<?xml version="1.0" encoding="UTF-8"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" """ +
            """type="static" mediaPresentationDuration="PT3M0S"><Period id="0">""" +
            """<AdaptationSet id="0" contentType="audio" mimeType="audio/mp4">""" +
            """<Representation id="0" codecs="flac" bandwidth="2500000" """ +
            """audioSamplingRate="96000">""" +
            """<SegmentTemplate timescale="96000" initialization="https://audio.example/0.mp4" """ +
            """media="https://audio.example/1.mp4" startNumber="1"/>""" +
            """</Representation></AdaptationSet></Period></MPD>"""

    private val bts = "application/vnd.tidal.bts"
    private val mpd = "application/dash+xml"

    /** The reads that find the address of the sound in an answer. */
    private val streams = arrayOf<Pair<String, suspend (TidalClient) -> Any?>>(
        "stream" to { it.stream("1", AudioQuality.HI_RES_LOSSLESS) },
        "video" to { it.videoUrl("1") }
    )

    // Each kind of damage has a test of its own. In one test they took up to 198 of the 240
    // seconds that a test has on Android 11 to 12L.
    @Test fun streams() = broken(3_000, playback(bts, Broken.text(direct)), *streams)

    @Test fun streamsOfDash() = broken(3_000, playback(mpd, dash), *streams)

    /** The manifest is a file inside the answer, so it gets its own changes. */
    private fun manifests(type: String, damaged: Arb<String>) = runBlocking<Unit> {
        checkAll(Generated.cases(3_000), damaged) { manifest ->
            answer = Broken.text(playback(type, manifest))
            for ((name, read) in streams) {
                requests = 0
                Broken.readOrRefuse({ "$name, $type: $manifest" }) {
                    withTimeout(20_000) { read(client()) }
                }
            }
        }
    }

    @Test fun manifestsWithOtherValues() = manifests(bts, Broken.answers(direct))

    private val otherTexts get() = Broken.texts(dash, Broken.text(direct))

    @Test fun manifestsWithOtherTexts() = manifests(bts, otherTexts)

    @Test fun manifestsOfDashWithOtherTexts() = manifests(mpd, otherTexts)

    /**
     * The read of an answer that nests far deeper than any real one. Recursive parsers, such as the
     * ones of Android, end in a StackOverflowError for it, which no reader catches.
     */
    private fun refused(name: String, read: () -> Any?) {
        val error = runCatching(read).exceptionOrNull()
        if (error == null || !Broken.isClean(error)) {
            throw AssertionError("$name: no clean refusal, got ${error?.javaClass?.name}", error)
        }
    }

    private fun refusedRead(name: String, read: suspend (TidalClient) -> Any?) = refused(name) {
        runBlocking { withTimeout(20_000) { read(client()) } }
    }

    private val arrays = "["
    private val objects = "{\"a\":"

    /** The manifest is a file inside the answer. */
    private fun aManifestThatNestsTooDeeply(open: String) {
        answer = Broken.text(playback(bts, open.repeat(DEEP)))
        for ((name, read) in listOf<Pair<String, suspend (TidalClient) -> Any?>>(
            "stream" to { it.stream("1", AudioQuality.HI_RES_LOSSLESS) },
            "video" to { it.videoUrl("1") }
        )) {
            requests = 0
            refusedRead("$name, manifest $open", read)
        }
    }

    // Fixes: Crash on an answer with thousands of nested brackets
    @Test fun aManifestOfDeepArrays() = aManifestThatNestsTooDeeply(arrays)

    @Test fun aManifestOfDeepObjects() = aManifestThatNestsTooDeeply(objects)

    @Test fun aDashManifestThatNestsTooDeeply() {
        // The manifest is XML, which Android reads into a tree by recursion as well.
        val deep = "<a>".repeat(DEEP) + "</a>".repeat(DEEP)
        answer = Broken.text(playback(mpd, deep))
        requests = 0
        refusedRead("stream, dash manifest") { it.stream("1", AudioQuality.HI_RES_LOSSLESS) }
    }

    private fun anAnswerThatNestsTooDeeply(open: String) {
        answer = open.repeat(DEEP)
        requests = 0
        refusedRead("search, answer $open") { it.search("words") }
        requests = 0
        refusedRead("saved tracks, answer $open") { it.allFavorites() }
    }

    @Test fun anAnswerOfDeepArrays() = anAnswerThatNestsTooDeeply(arrays)

    @Test fun anAnswerOfDeepObjects() = anAnswerThatNestsTooDeeply(objects)

    private fun aSignInThatNestsTooDeeply(open: String) {
        token = open.repeat(DEEP)
        answer = "{}"
        requests = 0
        refusedRead("renewed sign-in, answer $open") { client(expiresAt = 0).probeLibrary() }
    }

    @Test fun aRenewedSignInOfDeepArrays() = aSignInThatNestsTooDeeply(arrays)

    @Test fun aRenewedSignInOfDeepObjects() = aSignInThatNestsTooDeeply(objects)

    private fun aListOfReleasesThatNestsTooDeeply(open: String) =
        refused("update check, $open") { UpdateCheck.newest(open.repeat(DEEP)) }

    @Test fun aListOfDeepArrays() = aListOfReleasesThatNestsTooDeeply(arrays)

    @Test fun aListOfDeepObjects() = aListOfReleasesThatNestsTooDeeply(objects)

    private fun aTokenCheckThatNestsTooDeeply(open: String) {
        val server = ListenBrainzClient(http, { "https://listenbrainz.example" }, { "token" })
        answer = open.repeat(DEEP)
        requests = 0
        val error = runCatching { server.validate() }.exceptionOrNull()
        if (error !is ServiceException) {
            throw AssertionError("token check, $open: ${error?.javaClass?.name}", error)
        }
    }

    @Test fun aTokenCheckOfDeepArrays() = aTokenCheckThatNestsTooDeeply(arrays)

    @Test fun aTokenCheckOfDeepObjects() = aTokenCheckThatNestsTooDeeply(objects)

    @Test fun aRenewedSignIn() = runBlocking<Unit> {
        checkAll(
            Generated.cases(3_000),
            Broken.answers(
                mapOf(
                    "access_token" to "new",
                    "refresh_token" to "next",
                    "token_type" to "Bearer",
                    "expires_in" to 86400
                )
            )
        ) { text ->
            token = text
            answer = "{}"
            requests = 0
            Broken.readOrRefuse({ text }) { client(expiresAt = 0).probeLibrary() }
        }
    }

    @Test fun aTokenCheckOfAScrobblingServer() = runBlocking<Unit> {
        val server = ListenBrainzClient(http, { "https://listenbrainz.example" }, { "token" })
        checkAll(
            Generated.cases(3_000),
            Broken.answers(
                mapOf(
                    "code" to 200,
                    "message" to "Token valid.",
                    "valid" to true,
                    "user_name" to "ana"
                )
            )
        ) { text ->
            answer = text
            requests = 0
            // The check shows the listener a message for a failure of the service or of the
            // connection, and for nothing else, so a JSON error is not a clean error here.
            try {
                val _ = server.validate()
            } catch (_: ServiceException) {
            } catch (_: java.io.IOException) {
            } catch (error: Exception) {
                throw AssertionError("${error.javaClass.name} for ${text.take(1_500)}", error)
            }
        }
    }

    @Test fun theListOfReleases() = runBlocking<Unit> {
        checkAll(
            Generated.cases(3_000),
            Broken.answers(
                listOf(
                    mapOf(
                        "tag_name" to "v0.8.4",
                        "html_url" to "https://example.com/0.8.4",
                        "draft" to false
                    ),
                    mapOf("tag_name" to "v0.8.3", "html_url" to "https://example.com/0.8.3")
                )
            )
        ) { text ->
            Broken.readOrRefuse({
                text
            }) { UpdateCheck.newest(text)?.let { UpdateCheck.isNewer("0.8.4", it.version) } }
        }
    }

    private companion object {
        const val MAX_REQUESTS = 1_000

        /** Far deeper than any answer, and deep enough to end any parser that recurses. */
        const val DEEP = 200_000
    }
}
