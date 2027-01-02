package io.github.yyan115.opentune

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.AppSettings
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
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

/** The listener changes the scrobbling settings while the app sends listens. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ScrobblingLoginTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val models = ViewModelStore()
    private lateinit var model: MainViewModel

    /** The requests that arrived, each as its server and its token. */
    private val sent = CopyOnWriteArrayList<String>()

    /** Called for each request, before its answer. */
    @Volatile private var before: (Request) -> Unit = {}

    /** Called before a change of the settings begins. */
    @Volatile private var beforeSettings: () -> Unit = {}

    /** While it is set, what is changed in the settings does not reach the disk. */
    private var lost = false

    private val watched = object : ContextWrapper(app) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor {
                    beforeSettings()
                    return if (lost) Lost() else real.edit()
                }
            }
        }
    }

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val token = chain.request().header("Authorization").orEmpty().removePrefix("Token ")
            sent += "${chain.request().url.host} $token"
            before(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"status":"ok"}""".toResponseBody(null)).build()
        }.build()
        val sessions = SecureSessionStore(app) { key }
        ReflectionHelpers.setField(app, "sessions\$delegate", lazyOf(sessions))
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        ReflectionHelpers.setField(app, "settings\$delegate", lazyOf(AppSettings(watched)))
        model = ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[
            MainViewModel::class.java
        ]
        save(enabled = true, "first")
        upload()
    }

    @After fun close() = models.clear()

    private fun save(enabled: Boolean, name: String) {
        model.saveScrobbling(enabled, "https://$name.invalid", "token-of-$name")
    }

    /**
     * Sends what waits, and is over when no other upload runs. Saving starts one that needs the
     * main thread to end, so the main thread goes on meanwhile.
     */
    private fun upload() {
        val upload = CoroutineScope(Dispatchers.IO).async { app.scrobbler.flush() }
        goOnUntil("The upload ends") { upload.isCompleted }
    }

    /** Lets the main thread go on until [done]. */
    private fun goOnUntil(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            assertTrue("$what within 20 s", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun wait(listens: Int) =
        repeat(listens) { app.library.queueScrobble(it.toLong(), """{"listened_at":$it}""") }

    // Fixes: Waiting plays still sent after scrobbling was turned off
    // Fixes the kind (table): Waiting plays still sent after scrobbling was turned off
    @Test fun everyBatchGoesWithTheSettingsOfItsMoment() {
        // What the listener does while the first of three batches is sent, with what follows.
        val rows = mapOf<String, Pair<() -> Unit, List<String>>>(
            "nothing" to ({} to List(2) { "first.invalid token-of-first" }),
            "scrobbling goes off" to ({ save(enabled = false, "first") } to emptyList()),
            "the token goes" to
                (
                    {
                        val _ = model.saveScrobbling(true, "https://first.invalid", "")
                    } to emptyList()
                    ),
            "another server" to
                ({ save(enabled = true, "second") } to List(2) { "second.invalid token-of-second" })
        )
        for ((name, row) in rows) {
            val (change, after) = row
            app.library.scrobblesSent(app.library.pendingScrobbles(500).map { it.first })
            save(enabled = true, "first")
            upload()
            wait(listens = 101)
            sent.clear()
            before = {
                before = {}
                change()
            }
            upload()
            assertEquals(name, listOf("first.invalid token-of-first") + after, sent.toList())
            val left = if (after.isEmpty()) 51 else 0
            assertEquals(name, left, app.library.pendingScrobbles(500).size)
        }
    }

    // Fixes: Scrobbling token sent to the previous server when server and token are changed together
    // Fixes the kind (table): Scrobbling token sent to the previous server when server and token are changed together
    @Test fun aTokenOnlyReachesItsOwnServer() {
        val song = Track("231001", "Song", "Artist")
        val sends = mapOf<String, suspend () -> Unit>(
            "a finished listen" to { app.scrobbler.listened(song, 1_000) },
            "playing now" to { app.scrobbler.playingNow(song) },
            "waiting listens" to { app.scrobbler.flush() }
        )
        for ((name, send) in sends) {
            save(enabled = true, "first")
            upload()
            wait(listens = 1)
            sent.clear()
            var sender: Thread? = null
            // The new token is stored by then, and the server is still the one before. A request
            // either goes out now, or it waits until both are changed.
            beforeSettings = {
                beforeSettings = {}
                sender = thread { runBlocking { send() } }
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                while (sent.isEmpty() && !aRequestWaits()) {
                    assertTrue("The request neither goes out nor waits", System.nanoTime() < end)
                    Thread.sleep(1)
                }
            }
            save(enabled = true, "second")
            val sending = checkNotNull(sender) { "The settings were not changed" }
            goOnUntil("The request ends") { !sending.isAlive }
            upload()
            assertEquals(name, listOf("second.invalid token-of-second"), sent.distinct())
        }
    }

    // Fixes: Scrobbling token sent to the previous server when server and token are changed together
    @Test fun aTokenGoesToItsServerAlsoWhileTheSettingsNameAnother() {
        // The settings on the disk still name the server before, and nothing has put them right.
        lost = true
        save(enabled = true, "second")
        lost = false
        // The upload that the save starts is over before a listen waits.
        upload()
        ReflectionHelpers.setField(app, "settings\$delegate", lazyOf(AppSettings(watched)))
        wait(listens = 1)
        sent.clear()
        upload()
        assertEquals(listOf("second.invalid token-of-second"), sent.toList())
    }

    // Fixes: Scrobbling token sent to the previous server when server and token are changed together
    @Test fun aNewTokenNeverReachesTheServerBeforeWhenTheSettingsAreNotWritten() {
        lost = true
        save(enabled = true, "second")
        lost = false
        // The upload that the save starts is over before a listen waits.
        upload()
        // The app ends here. Its next start reads the settings that are on the disk.
        ReflectionHelpers.setField(app, "settings\$delegate", lazyOf(AppSettings(watched)))
        app.scrobbler.restore()
        wait(listens = 1)
        sent.clear()
        upload()
        assertEquals(listOf("second.invalid token-of-second"), sent.toList())
        assertEquals("https://second.invalid", app.settings.state.value.scrobbleServer)
    }

    /** Whether a thread waits for the lock of the login. */
    private fun aRequestWaits() = Thread.getAllStackTraces().any { (thread, stack) ->
        thread.state == Thread.State.BLOCKED &&
            "Scrobbler" in stack.firstOrNull()?.className.orEmpty()
    }
}

/** An editor whose changes are lost, as with a storage that refuses them. */
private class Lost : SharedPreferences.Editor {
    override fun putString(key: String?, value: String?) = this

    override fun putStringSet(key: String?, values: MutableSet<String>?) = this

    override fun putInt(key: String?, value: Int) = this

    override fun putLong(key: String?, value: Long) = this

    override fun putFloat(key: String?, value: Float) = this

    override fun putBoolean(key: String?, value: Boolean) = this

    override fun remove(key: String?) = this

    override fun clear() = this

    override fun commit() = false

    override fun apply() = Unit
}
