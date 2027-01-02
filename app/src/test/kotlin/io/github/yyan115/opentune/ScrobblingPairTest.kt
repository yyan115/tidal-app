package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.ScrobbleDialog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** What the dialog for ListenBrainz saves: a token stays with the server that it was typed for. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ScrobblingPairTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val models = ViewModelStore()
    private val screen = ViewModelStore()
    private val model by lazy {
        ViewModelProvider(
            models,
            ViewModelProvider.AndroidViewModelFactory(app as Application)
        )[MainViewModel::class.java]
    }
    private var closed = false

    @Before fun aListenerWhoScrobbles() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"status":"ok"}""".toResponseBody(null)).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        ReflectionHelpers.setField(
            app,
            "sessions\$delegate",
            lazyOf(SecureSessionStore(app) { key })
        )
        stored(FIRST)
    }

    @After fun close() {
        models.clear()
        screen.clear()
    }

    private fun stored(server: String) {
        app.sessions.setScrobbleToken("first", server)
        app.settings.update { it.copy(scrobble = true, scrobbleServer = server) }
    }

    private fun showDialog(open: () -> Boolean = { true }): StateRestorationTester {
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore = screen
        }
        val restoration = StateRestorationTester(compose)
        val settings = app.settings.state.value
        restoration.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                OpenTuneTheme("dark") {
                    if (open()) ScrobbleDialog(settings, model) { closed = true }
                }
            }
        }
        return restoration
    }

    private fun type(field: Int, text: String) =
        compose.onAllNodes(hasSetTextAction())[field].performTextReplacement(text)

    private fun save() {
        val _ = compose.onNodeWithText("Save").performClick()
    }

    private fun pair() = app.settings.state.value.scrobbleServer to app.sessions.scrobbleToken()

    @Test fun aTypedTokenStaysWithItsServerWhenTheScreenIsBuiltAgain() {
        val restoration = showDialog()
        type(SERVER, SECOND)
        type(TOKEN, "second")
        restoration.emulateSavedInstanceStateRestore()
        save()
        compose.waitUntil(10_000) { closed }
        assertEquals(SECOND to "second", pair())
    }

    @Test fun theStoredTokenIsNotPutBesideAnotherServerAfterTheEndOfTheApp() {
        val restoration = showDialog()
        type(SERVER, SECOND)
        type(TOKEN, "second")
        // The end of the app keeps the saved state of the screen and nothing in memory.
        screen.clear()
        restoration.emulateSavedInstanceStateRestore()
        save()
        compose.waitUntil(10_000) { closed }
        assertFalse("The first token went to the second server", pair() == SECOND to "first")
    }

    @Test fun aDialogThatIsOpenedAnewShowsTheStoredTokenBesideItsServer() {
        var open by mutableStateOf(true)
        val _ = showDialog { open }
        type(SERVER, SECOND)
        type(TOKEN, "second")
        // The dialog goes without Save or Cancel, as with the screen under it.
        open = false
        compose.waitForIdle()
        open = true
        compose.waitForIdle()
        save()
        compose.waitUntil(10_000) { closed }
        assertEquals(FIRST to "first", pair())
    }

    @Config(shadows = [NoCleartext::class])
    @Test
    fun aTokenCanBeRemovedWhileTheStoredServerCannotBeReached() {
        val server = "http://192.168.1.5:42010"
        stored(server)
        assertEquals(null, model.saveScrobbling(false, server, ""))
        assertEquals(server to null, pair())
        assertFalse(app.settings.state.value.scrobble)
    }

    @Test fun savingAnotherLoginDoesNotHoldTheScreenUntilTheLibraryIsFree() {
        app.library.queueScrobble(1, "{}")
        app.scrobbler.hold(listensWait = true)
        val _ = showDialog()
        type(TOKEN, "second")
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        var free = false
        // Another change of the library, which ends when the test says so, or after a while.
        val change = thread {
            synchronized(app.library) {
                held.countDown()
                val _ = release.await(8, TimeUnit.SECONDS)
                free = true
            }
        }
        held.await()
        save()
        assertFalse("Save waited for the library", free)
        release.countDown()
        change.join()
        compose.waitUntil(10_000) { closed }
        assertEquals(0, app.library.pendingScrobbles().size)
        assertFalse(app.sessions.loginHeld)
    }

    private companion object {
        const val FIRST = "https://first.example"
        const val SECOND = "https://second.example"
        const val SERVER = 0
        const val TOKEN = 1
    }
}
