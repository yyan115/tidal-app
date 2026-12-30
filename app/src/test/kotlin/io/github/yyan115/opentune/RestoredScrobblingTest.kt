package io.github.yyan115.opentune

import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * A backup holds the scrobbling switch and the server, and never the token. The settings say On
 * only where listens can go out, and a token goes only to the server that it was entered for.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class RestoredScrobblingTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()

    /** While it is set, the keystore gives no key. */
    private var busy = false

    /** The requests that arrived, each as its server and its token. */
    private val sent = CopyOnWriteArrayList<String>()
    private val models = ViewModelStore()
    private lateinit var model: MainViewModel

    @Before fun open() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val token = chain.request().header("Authorization").orEmpty().removePrefix("Token ")
            sent += "${chain.request().url.host} $token"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"status":"ok"}""".toResponseBody(null)).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        val sessions = SecureSessionStore(app) { if (busy) error("busy") else key }
        ReflectionHelpers.setField(app, "sessions\$delegate", lazyOf(sessions))
        model = MainViewModel(app)
        models.put("model", model)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun close() = models.clear()

    private fun await(job: Job) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!job.isCompleted) {
            assertTrue("It ends within 60 s", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Restores the backup of a phone that sends its listens to [server]. */
    private fun restore(server: String) {
        val settings = """{"scrobble":true,"scrobbleServer":"$server"}"""
        val file = File(app.cacheDir, "backup.json")
        file.writeText("""{"format":"opentune-backup","version":1,"settings":$settings}""")
        await(model.importBackup(Uri.fromFile(file)))
    }

    private fun upload() = await(CoroutineScope(Dispatchers.IO).async { app.scrobbler.flush() })

    private val switch get() = app.settings.state.value.scrobble

    // Fixes: Scrobbling shown as on after a restore on a phone without the ListenBrainz token
    @Test fun aRestoreOnAPhoneWithoutTheTokenLeavesScrobblingOff() {
        restore(SERVER)
        assertEquals(false, switch)
        assertEquals(
            "The server of the backup is kept",
            SERVER,
            app.settings.state.value.scrobbleServer
        )
    }

    // Fixes the kind (table): Scrobbling shown as on after a restore on a phone without the ListenBrainz token
    @Test fun theSwitchSaysOnOnlyWhileATokenIsStored() {
        // What the phone holds, what happens, and what the switch says then.
        val rows = mapOf<String, Pair<() -> Unit, Boolean>>(
            "a restore with the token of its server" to (
                {
                    app.sessions.setScrobbleToken("token", SERVER)
                    restore(SERVER)
                } to true
                ),
            "a restore that moves to another server" to (
                {
                    app.sessions.setScrobbleToken("token", SERVER)
                    restore("https://other.invalid")
                } to false
                ),
            "a restore without a token" to ({ restore(SERVER) } to false),
            "the next start after the token was lost" to (
                {
                    app.sessions.setScrobbleToken("")
                    app.settings.update { it.copy(scrobble = true, scrobbleServer = SERVER) }
                    await(app.account.start())
                } to false
                ),
            "the next start while the token cannot be read" to (
                {
                    app.sessions.setScrobbleToken("token", SERVER)
                    app.settings.update { it.copy(scrobble = true, scrobbleServer = SERVER) }
                    busy = true
                    await(app.account.start())
                    busy = false
                } to true
                )
        )
        for ((name, row) in rows) {
            val (act, on) = row
            app.sessions.setScrobbleToken("")
            app.settings.update { it.copy(scrobble = false, scrobbleServer = SERVER) }
            act()
            assertEquals(name, on, switch)
        }
    }

    // Fixes: ListenBrainz token kept for the server of a restored backup while the phone could not read it
    // Fixes the kind (table): ListenBrainz token kept for the server of a restored backup while the phone could not read it
    @Test fun aTokenNeverReachesTheServerOfABackup() {
        for (unreadable in listOf(false, true)) {
            sent.clear()
            // A token of version 0.8.5, which did not keep its server with it.
            app.sessions.setScrobbleToken("token")
            app.settings.update { it.copy(scrobble = true, scrobbleServer = SERVER) }
            app.library.clearScrobbles()
            busy = unreadable
            restore("https://other.invalid")
            busy = false
            // The listener goes on with the same settings, and a listen waits.
            app.settings.update { it.copy(scrobble = true) }
            app.library.queueScrobble(1, """{"listened_at":1}""")
            upload()
            val row = "The token could not be read: $unreadable"
            assertEquals(row, emptyList<String>(), sent.filter { "other.invalid token" in it })
        }
    }

    private companion object {
        const val SERVER = "https://listens.invalid"
    }
}
