package io.github.yyan115.opentune.core

import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The readers refuse an answer that nests deeper than any real one. An answer of 100 levels is
 * valid JSON that the library of the build machine parses, so only a limit of the reader itself
 * refuses it here. On Android, the parser runs out of stack for thousands of levels, see
 * BrokenAnswersTest.
 */
class DeepNestingTest {
    private fun arrays(depth: Int) = "[".repeat(depth) + "]".repeat(depth)
    private fun objects(depth: Int) = "{\"a\":".repeat(depth) + "1" + "}".repeat(depth)

    private val deepField = "\"deep\":" + objects(100)

    // Fixes: Crash on an answer with thousands of nested brackets
    @Test fun aStreamManifestThatNestsTooDeeplyIsRefused() {
        fun response(manifest: String) = JSONObject().apply {
            put("manifestMimeType", "application/vnd.tidal.bts")
            put("manifest", Base64.getEncoder().encodeToString(manifest.toByteArray()))
        }
        val flac = "\"urls\":[\"https://audio.example/1.flac\"]"
        val parsed = StreamManifest.parse(response("{$flac}"))
        assertEquals("https://audio.example/1.flac", parsed.uri)
        assertThrows(JSONException::class.java) {
            val _ = StreamManifest.parse(response("{$flac,$deepField}"))
        }
        assertEquals(
            "https://audio.example/1.flac",
            StreamManifest.parseVideo(response("{$flac}"))
        )
        assertThrows(ServiceException::class.java) {
            val _ = StreamManifest.parseVideo(response("{$flac,$deepField}"))
        }
    }

    // Fixes: Crash on an answer with thousands of nested brackets
    @Test fun aDashManifestThatNestsTooDeeplyIsRefused() {
        val real = """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period><AdaptationSet>""" +
            """<Representation codecs="flac"><SegmentTemplate media="1.mp4"/>"""
        val end = "</Representation></AdaptationSet></Period></MPD>"
        fun response(manifest: String) = JSONObject().apply {
            put("manifestMimeType", "application/dash+xml")
            put("manifest", Base64.getEncoder().encodeToString(manifest.toByteArray()))
        }
        assertEquals("flac", StreamManifest.parse(response(real + end)).codec)
        val deep = "<a>".repeat(100) + "</a>".repeat(100)
        val error = assertThrows(ServiceException::class.java) {
            val _ = StreamManifest.parse(response(real + deep + end))
        }
        assertEquals(Problem.STREAM_INVALID, error.problem)
    }

    // Fixes: Crash on an answer with thousands of nested brackets
    @Test fun aListOfReleasesThatNestsTooDeeplyIsRefused() {
        val release = """{"tag_name":"v9.0.0","html_url":"https://example.com/9""""
        assertEquals("9.0.0", UpdateCheck.newest("[$release}]")?.version)
        assertThrows(JSONException::class.java) {
            val _ = UpdateCheck.newest("[$release,$deepField}]")
        }
    }

    private fun answering(body: String) = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody("application/json".toMediaType())).build()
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

    // Fixes: Crash on an answer with thousands of nested brackets
    @Test fun anAnswerOfTidalThatNestsTooDeeplyIsRefused() {
        fun client(body: String) = TidalClient(
            { ClientIdentity("id", "secret") },
            Sessions(Session("access", "refresh", Long.MAX_VALUE, "1", "US")),
            answering(body)
        )
        runBlocking { client("""{"totalNumberOfItems":0,"items":[]}""").probeLibrary() }
        val error = assertThrows(ServiceException::class.java) {
            runBlocking {
                val _ = client("""{"totalNumberOfItems":0,"items":[],$deepField}""").probeLibrary()
            }
        }
        assertEquals(Problem.UNREADABLE_RESPONSE, error.problem)
        assertTrue(error.cause is JSONException)
        assertThrows(ServiceException::class.java) {
            runBlocking { val _ = client(arrays(200_000)).probeLibrary() }
        }
    }

    // Fixes: Crash on an answer with thousands of nested brackets
    @Test fun aTokenCheckThatNestsTooDeeplyIsRefused() {
        fun check(body: String) =
            ListenBrainzClient(answering(body), { "https://listenbrainz.example/" }, { "t" })
                .validate()
        assertEquals("ana", check("""{"valid":true,"user_name":"ana"}"""))
        val error = assertThrows(ServiceException::class.java) {
            val _ = check("""{"valid":true,"user_name":"ana",$deepField}""")
        }
        assertEquals(Problem.SCROBBLE_CHECK_FAILED, error.problem)
        assertTrue(error.cause is JSONException)
    }
}
