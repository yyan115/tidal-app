package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.AccountWork
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.PageOpener
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.ReleasePage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The title and the songs of a playlist on their way to its page. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PageOpenerTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val server = promptServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ui = MutableStateFlow(AppState())
    private val pages = PageOpener(app, AccountWork(scope), ui)
    private val mine = Release("8", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9")
    private val renamed = mine.copy(title = "Yours")

    /** The requests for the songs. Their answers wait until [gate] is open. */
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile private var gate = CountDownLatch(0)

    /** Whether TIDAL refuses the songs. */
    @Volatile private var refuses = false

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                requests += "${url.encodedPath}?${url.query}"
                check(gate.await(1, TimeUnit.MINUTES)) { "The gate stays closed" }
                if (refuses) return MockResponse().setResponseCode(404)
                val first = url.queryParameter("offset")?.toInt() ?: 0
                val limit = url.queryParameter("limit")?.toInt() ?: 100
                val items = (first until minOf(SONGS, first + limit)).joinToString(",") {
                    """{"type":"track","item":{"id":$it,"title":"Song $it"}}"""
                }
                return MockResponse()
                    .setBody("""{"totalNumberOfItems":$SONGS,"items":[$items]}""")
            }
        }
        server.start()
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                object : SessionStore {
                    override fun read() = Session("a", "r", Long.MAX_VALUE, "9", "IN")
                    override fun write(session: Session) = Unit
                    override fun clear() = Unit
                },
                app.http,
                apiBase = server.url("/v1/").toString(),
                authBase = server.url("/oauth/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
        )
    }

    @After fun stop() {
        gate.countDown()
        scope.cancel()
        app.replaceTidal(null)
        server.shutdown()
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            check(System.nanoTime() < end) { "Waited for: $what, ${requests.toList()}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    /** Waits until no songs are on their way any more, whether they arrived or not. */
    private fun untilNothingLoads() = until("the end of every load") {
        scope.coroutineContext.job.children.all { it.children.none() }
    }

    private fun releases() = ui.value.opened.list.filterIsInstance<ReleasePage>()

    @Test fun aNewNameIsInEveryPlaceOfThePlaylist() {
        pages.open(mine)
        pages.open(PageRoute("artist"))
        pages.open(mine)
        untilNothingLoads()
        pages.rename(renamed)
        assertEquals(listOf("Yours", "Yours"), releases().map { it.release.title })
        assertEquals(listOf(SONGS, SONGS), releases().map { it.tracks.size })
    }

    @Test fun aNewNameStaysWhenTheAnswerForTheSongsComesAfterIt() {
        for (refusal in listOf(false, true)) {
            refuses = refusal
            requests.clear()
            gate = CountDownLatch(1)
            pages.open(mine)
            until("the request") { requests.isNotEmpty() }
            pages.rename(renamed)
            assertEquals("While the songs load", "Yours", releases().single().release.title)
            gate.countDown()
            untilNothingLoads()
            val page = releases().single()
            assertEquals("The songs are refused: $refusal", "Yours", page.release.title)
            assertEquals(if (refusal) 0 else SONGS, page.tracks.size)
            assertEquals("The page says why", refusal, page.error != null)
            pages.closeAll()
        }
    }

    /** A page over the playlist opens the same playlist, which is then open in two places. */
    @Test fun aPlaylistThatOpensAgainKeepsItsSongsWhileTheyLoad() {
        for (refusal in listOf(false, true)) {
            refuses = false
            pages.open(mine)
            untilNothingLoads()
            pages.open(PageRoute("artist"))
            refuses = refusal
            gate = CountDownLatch(1)
            pages.open(mine)
            val both = listOf(SONGS, SONGS)
            assertEquals("While they load", both, releases().map { it.tracks.size })
            gate.countDown()
            untilNothingLoads()
            // An answer that fails takes the place of the songs, as for any other page.
            val after = if (refusal) listOf(0, 0) else both
            assertEquals("The answer fails: $refusal", after, releases().map { it.tracks.size })
            assertEquals(listOf(refusal, refusal), releases().map { it.error != null })
            pages.closeAll()
        }
    }

    /** The songs of a long playlist arrive in several answers. */
    @Test fun aPlaylistThatWasClosedIsNotAskedForAnyFurther() {
        val ways = mapOf<String, () -> Unit>(
            "nothing" to {},
            "Back" to pages::back,
            "another main screen" to pages::closeAll,
            "its deletion" to { pages.close(mine.id) }
        )
        val asked = ways.mapValues { (name, close) ->
            requests.clear()
            gate = CountDownLatch(1)
            pages.open(mine)
            until("the request before $name") { requests.isNotEmpty() }
            val before = requests.size
            close()
            gate.countDown()
            untilNothingLoads()
            pages.closeAll()
            requests.size - before
        }
        assertEquals(
            "The requests that follow",
            setOf("nothing"),
            asked.filterValues {
                it > 0
            }.keys
        )
    }

    private companion object {
        const val SONGS = 250
    }
}
