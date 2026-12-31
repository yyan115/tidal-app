package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SettingsScreen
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

/** Settings does not call an account connected whose session TIDAL has ended. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SessionEndedScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    /** What the sign-in server says for a grant that is gone. */
    private val answers = listOf(
        400 to """{"error":"invalid_grant"}""",
        401 to """{"error":"invalid_grant","sub_status":11102}"""
    )

    @Before fun start() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
    }

    @After fun close() = app.replaceTidal(null)

    private fun endedBy(status: Int, answer: String) = TidalClient(
        { ClientIdentity("test", "test") },
        object : SessionStore {
            override fun read() = Session("access", "refresh", 0, "9", "US")
            override fun write(session: Session) = Unit
            override fun clear() = Unit
        },
        answeringClient { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("Refused").body(answer.toResponseBody(null)).build()
        }
    )

    // Fixes the kind (table): Settings showing Connected to TIDAL after TIDAL ended the session
    @Test fun settingsSaysThatTheSessionExpiredForEveryAnswerThatEndsIt() {
        var shown by mutableStateOf<MainViewModel?>(null)
        compose.setContent {
            shown?.let { model ->
                val state by model.state.collectAsStateWithLifecycle()
                OpenTuneTheme("dark") { SettingsScreen(state, model, {}) {} }
            }
        }
        answers.forEach { (status, answer) ->
            app.replaceTidal(endedBy(status, answer))
            val owner = ViewModelStore()
            shown = ViewModelProvider(
                owner,
                ViewModelProvider.AndroidViewModelFactory(app)
            )[MainViewModel::class.java]
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(app.getString(R.string.error_session_expired)))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val connected = compose.onAllNodes(hasText(app.getString(R.string.settings_connected)))
            assertEquals(0, connected.fetchSemanticsNodes().size)
            shown = null
            compose.waitForIdle()
            owner.clear()
        }
    }
}
