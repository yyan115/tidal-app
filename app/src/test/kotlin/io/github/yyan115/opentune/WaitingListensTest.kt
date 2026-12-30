package io.github.yyan115.opentune

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.ScrobbleDialog
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * Listens that wait for ListenBrainz leave the phone for good only when a server took them or
 * refused them, whatever address the listener typed and whatever answers there.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WaitingListensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val models = ViewModelStore()

    /** The model of the app of the test, which the activity of the screen need not have. */
    private val model by lazy {
        ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[
            MainViewModel::class.java
        ]
    }

    /** The titles of the listens that the server took. */
    private val taken = CopyOnWriteArrayList<String>()

    /** What the server answers to a request, as its status and its body. */
    @Volatile private var answer: (List<String>) -> Pair<Int, String> = { 200 to OK }

    @Before fun aListenerWhoScrobbles() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val titles = titles(chain.request())
            val (status, body) = answer(titles)
            if (status == 200 && body == OK) taken += titles
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("Answer").body(body.toResponseBody(null)).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        ReflectionHelpers.setField(
            app,
            "sessions\$delegate",
            lazyOf(
                SecureSessionStore(app) {
                    key
                }
            )
        )
        app.sessions.setScrobbleToken("token")
        app.settings.update { it.copy(scrobble = true, scrobbleServer = SERVER) }
    }

    @After fun close() = models.clear()

    private fun titles(request: Request): List<String> {
        val sent = Buffer()
        val body = request.body ?: return emptyList()
        body.writeTo(sent)
        val listens = JSONObject(sent.readUtf8()).getJSONArray("payload")
        return List(listens.length()) {
            listens.getJSONObject(it).getJSONObject("track_metadata").getString("track_name")
        }
    }

    private fun waiting(vararg titles: String) {
        app.library.clearScrobbles()
        titles.forEachIndexed { time, title ->
            val listen = """{"listened_at":$time,"track_metadata":{"track_name":"$title"}}"""
            app.library.queueScrobble(time.toLong(), listen)
        }
    }

    /**
     * Sends what waits, and is over when no other upload runs. Saving starts one that needs the
     * main thread to end, so the main thread goes on meanwhile.
     */
    private fun upload() {
        val upload = CoroutineScope(Dispatchers.IO).async { app.scrobbler.flush() }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!upload.isCompleted) {
            assertTrue("The upload ends within 20 s", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private val left get() = app.library.pendingScrobbles(500).size

    // Fixes: Waiting ListenBrainz listens deleted by a wrong server address or a login page
    @Test fun anAddressWithoutItsSchemeIsNotSavedAndCostsNoListen() {
        var closed = false
        val settings = app.settings.state.value
        compose.setContent {
            OpenTuneTheme("dark") {
                ScrobbleDialog(settings, model) { closed = true }
            }
        }
        waiting("one", "two", "three")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("api.listenbrainz.org")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        upload()
        assertEquals("Listens that wait", 3, left + taken.size)
        assertEquals(SERVER, app.settings.state.value.scrobbleServer)
        assertEquals("The dialog stays open", false, closed)
        compose.onNodeWithText("The server address is not valid").performScrollTo()
            .assertIsDisplayed()
    }

    // Fixes the kind (table): Waiting ListenBrainz listens deleted by a wrong server address or a login page
    @Test fun aListenLeavesOnlyWhenTheServerTookItOrRefusedIt() {
        val error = """{"code":0,"error":"No"}"""
        val page = "<html><body>Sign in to this network</body></html>"
        // Each answer, with the number of the three listens that wait after it.
        val answers = mapOf(
            (200 to OK) to 0,
            (200 to """{"status":"ok","recording_msid":"m"}""") to 0,
            (200 to page) to 3,
            (200 to "") to 3,
            (200 to "{}") to 3,
            (200 to """{"code":200,"error":"Invalid Method"}""") to 3,
            (400 to page) to 3,
            (400 to """{"message":"Bad Request"}""") to 3,
            (401 to error) to 3,
            (403 to page) to 3,
            (404 to page) to 3,
            (404 to error) to 3,
            (405 to error) to 3,
            (429 to "") to 3,
            (502 to page) to 3,
            (503 to "") to 3,
            (400 to error) to 0,
            (409 to error) to 0,
            (413 to error) to 0,
            (422 to error) to 0
        )
        for ((given, wait) in answers) {
            waiting("one", "two", "three")
            answer = { given }
            upload()
            assertEquals("After ${given.first} ${given.second}", wait, left)
        }
        for (server in listOf("api.listenbrainz.org", "ftp://listens.example", "https://")) {
            waiting("one", "two", "three")
            // The address of an earlier version, which was saved without a check.
            app.settings.update { it.copy(scrobbleServer = server) }
            upload()
            assertEquals(server, 3, left)
        }
    }

    // Fixes the kind (table): Waiting ListenBrainz listens deleted by a wrong server address or a login page
    @Test fun aListenThatTheServerRefusesTakesNoOtherWithIt() {
        for (status in listOf(400, 409, 413, 422)) {
            taken.clear()
            waiting("one", "bad", "three")
            answer = { titles ->
                if ("bad" in titles) status to """{"error":"Refused"}""" else 200 to OK
            }
            upload()
            assertEquals("Status $status", listOf("one", "three"), taken.toList())
            assertEquals("Status $status", 0, left)
        }
    }

    private companion object {
        const val SERVER = "https://listens.invalid"
        const val OK = """{"status":"ok"}"""
    }
}
