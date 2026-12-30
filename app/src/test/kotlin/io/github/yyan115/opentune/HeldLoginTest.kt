package io.github.yyan115.opentune

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * A listener signs in after an update, and nobody can say whether they are the one who was signed
 * in before. The login for ListenBrainz waits then, switched off, with the listens that wait. It is
 * theirs again when they switch it on, and another login never gets those listens.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class HeldLoginTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val tidal = TwoListeners()
    private val key = KeyGenerator.getInstance("AES").generateKey()

    /** While it is set, the keystore gives no key. */
    private var busy = false
    private val models = ViewModelStore()
    private lateinit var model: MainViewModel

    private val server = "https://listens.invalid"
    private val download = Track("231100", "Download", "Artist", localUri = "file:///d.flac")

    @Before fun aListenerOfAnEarlierVersionSignsIn() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val store = SecureSessionStore(app) { if (busy) error("busy") else key }
        ReflectionHelpers.setField(app, "sessions\$delegate", lazyOf(store))
        app.replaceTidal(tidal.client)
        app.library.saveDownload(download, "key")
        app.settings.update { it.copy(scrobble = true, scrobbleServer = server) }
        app.sessions.setScrobbleToken("first-token")
        app.library.queueScrobble(1, """{"listened_at":1}""")
        onTheSide("the sign-in") { tidal.signIn("1") }
        model = MainViewModel(app)
        models.put("model", model)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun close() {
        models.clear()
        app.replaceTidal(null)
    }

    /** The switch, the server, the token and the number of listens that wait. */
    private fun login() = listOf(
        app.settings.state.value.scrobble,
        app.settings.state.value.scrobbleServer,
        app.sessions.scrobbleToken(),
        app.library.pendingScrobbles().size
    )

    @Test fun nothingIsSentWhileTheLoginWaits() {
        assertEquals(listOf(false, server, "first-token", 1), login())
    }

    @Test fun theLoginIsGivenBackOrItsListensAreRemovedByWhatTheListenerSaves() {
        val other = "https://other.invalid"
        // What the listener saves, and whether the login and its listens are still held.
        val rows = mapOf(
            "switched on as it is" to Triple(true, server, "first-token") to (1 to false),
            "saved switched off" to Triple(false, server, "first-token") to (1 to true),
            "another token" to Triple(true, server, "second-token") to (0 to false),
            "another server" to Triple(true, other, "first-token") to (0 to false),
            "the token removed" to Triple(false, server, "") to (0 to false)
        )
        for ((row, wanted) in rows) {
            val (name, save) = row
            val (listens, held) = wanted
            app.sessions.setScrobbleToken("first-token")
            app.settings.update { it.copy(scrobble = false, scrobbleServer = server) }
            app.library.clearScrobbles()
            app.library.queueScrobble(1, "{}")
            app.scrobbler.hold(listensWait = true)
            val (enabled, address, token) = save
            model.saveScrobbling(enabled, address, token)
            assertEquals(name, listens, app.library.pendingScrobbles().size)
            assertEquals(name, held, app.sessions.loginHeld)
        }
    }

    // Fixes: Searches, queue and ListenBrainz uploads of a TIDAL account passed on to the next one after a sign-out in 0.8.5
    @Test fun aTokenThatCannotBeStoredRemovesNoListenThatWaits() {
        busy = true
        model.saveScrobbling(true, server, "second-token")
        busy = false
        assertEquals(listOf(false, server, "first-token", 1), login())
        assertEquals(true, app.sessions.loginHeld)
    }

    @Test fun listensThatCouldNotBeRemovedNeverGoToTheNewProfile() {
        app.library.writableDatabase.execSQL(
            "CREATE TRIGGER full BEFORE DELETE ON pending_scrobbles " +
                "BEGIN SELECT RAISE(ABORT,'full'); END"
        )
        model.saveScrobbling(true, server, "second-token")
        assertEquals("The login still waits", true, app.sessions.loginHeld)
        app.library.writableDatabase.execSQL("DROP TRIGGER full")
        model.saveScrobbling(true, server, "second-token")
        assertEquals("The listens that wait", 0, app.library.pendingScrobbles().size)
    }

    @Test fun aLoginThatWaitsSendsNothingAlsoWhenTheSwitchSaysOn() {
        val sent = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request().url.host
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"status":"ok"}""".toResponseBody(null)).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        // The settings can be from before the login began to wait, when they were not written.
        app.settings.update { it.copy(scrobble = true) }
        onTheSide("the upload") { app.scrobbler.flush() }
        assertEquals(emptyList<String>(), sent.toList())
    }

    @Test fun aRestoredBackupDoesNotSwitchTheLoginThatWaitsOn() {
        val backup = """{"format":"opentune-backup","version":1,"settings":{"scrobble":true}}"""
        val _ = BackupManager(app).restore { backup.byteInputStream() }
        assertEquals(listOf(false, server, "first-token", 1), login())
    }

    @Test fun aListenerAfterTheOneWhoNeverTookItOverDoesNotRemoveIt() {
        onTheSide("another listener") { tidal.signIn("2") }
        assertEquals(listOf(false, server, "first-token", 1), login())
    }
}
