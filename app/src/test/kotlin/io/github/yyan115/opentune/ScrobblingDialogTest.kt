package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import javax.crypto.KeyGenerator
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * What the listener types into the scrobbling settings is checked before it is used, and the
 * dialog says what is wrong with it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ScrobblingDialogTest {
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

    /** The requests that left the phone. */
    private val sent = CopyOnWriteArrayList<String>()
    private var closed = false

    @Before fun open() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request().url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"valid":true,"status":"ok"}""".toResponseBody(null))
                .build()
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
    }

    @After fun close() = models.clear()

    private fun showDialog() {
        val settings = app.settings.state.value
        compose.setContent {
            OpenTuneTheme("dark") {
                ScrobbleDialog(settings, model) { closed = true }
            }
        }
    }

    private fun type(field: Int, text: String) =
        compose.onAllNodes(hasSetTextAction())[field].performTextReplacement(text)

    private fun press(button: String) {
        compose.onNodeWithText(button).performClick()
    }

    /** Waits until the dialog shows [text]. */
    private fun says(text: String) {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).performScrollTo()
    }

    // Fixes: App closing on Check token when the pasted token holds a special character
    @Test fun aTokenWithASpecialCharacterIsRejectedByCheckAndBySave() {
        showDialog()
        // A curly quote, as a text of a web page or a message puts before a word.
        type(TOKEN, "${0x201C.toChar()}0f1c3a")
        compose.onNodeWithText("Check token").performScrollTo()
        press("Check token")
        says("The server rejected the token")
        press("Save")
        compose.waitForIdle()
        assertEquals("The dialog stays open", false, closed)
        assertEquals("No token is stored", null, app.sessions.scrobbleToken())
        assertEquals("Nothing leaves the phone", emptyList<String>(), sent.toList())
    }

    private companion object {
        const val SERVER = 0
        const val TOKEN = 1
    }
}
