package io.github.yyan115.opentune

import android.security.NetworkSecurityPolicy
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
import io.github.yyan115.opentune.core.ScrobbleServer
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers

/**
 * Android as the released app sets it up: no request goes out without encryption. Each question
 * gets a policy of its own, because the one of Android lives as long as the process.
 */
@Implements(NetworkSecurityPolicy::class)
class NoCleartext {
    @Implementation fun isCleartextTrafficPermitted(hostname: String?): Boolean = false

    companion object {
        @JvmStatic
        @Implementation
        fun getInstance(): NetworkSecurityPolicy =
            ReflectionHelpers.callConstructor(NetworkSecurityPolicy::class.java)
    }
}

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

    @Config(shadows = [NoCleartext::class])
    // Fixes: ListenBrainz server without https saved although the app cannot reach it
    @Test
    fun aServerWithoutHttpsIsRefusedByCheckAndBySave() {
        showDialog()
        type(SERVER, "http://192.168.1.5:42010")
        type(TOKEN, "token")
        compose.onNodeWithText("Check token").performScrollTo()
        press("Check token")
        says("The server address is not valid")
        press("Save")
        compose.waitForIdle()
        assertEquals("The dialog stays open", false, closed)
        assertEquals(ScrobbleServer.DEFAULT, app.settings.state.value.scrobbleServer)
        assertEquals("Nothing leaves the phone", emptyList<String>(), sent.toList())
    }

    @Config(shadows = [NoCleartext::class])
    // Fixes the kind (table): ListenBrainz server without https saved although the app cannot reach it
    @Test
    fun onlyAnAddressThatARequestCanReachIsSaved() {
        // Each address, with whether it is saved.
        val addresses = mapOf(
            "https://listens.example" to true,
            "HTTPS://listens.example:8443/apis/listenbrainz" to true,
            "" to true,
            "http://listens.example" to false,
            "HTTP://192.168.1.5:42010" to false,
            "http://[fd00::5]:8080/apis/listenbrainz" to false,
            "http://localhost" to false,
            "listens.example" to false
        )
        for ((address, saved) in addresses) {
            app.settings.update { it.copy(scrobbleServer = BEFORE) }
            model.saveScrobbling(true, address, "token")
            val stored = app.settings.state.value.scrobbleServer
            assertEquals(address, saved, stored == address.ifEmpty { ScrobbleServer.DEFAULT })
        }
    }

    private companion object {
        const val BEFORE = "https://before.example"
        const val SERVER = 0
        const val TOKEN = 1
    }
}
