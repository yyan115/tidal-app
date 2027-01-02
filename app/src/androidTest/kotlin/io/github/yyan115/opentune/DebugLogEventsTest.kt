package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.RequestLog
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Each kind of line of the debug log comes from a real event: the test plays music, uses the
 * controls, changes settings and the network, and reads what the app wrote. What another app or the
 * hardware does is caused by scripts/check_outside_events.sh.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DebugLogEventsTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val network = RealNetwork()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private var started = 0L
    private lateinit var kept: io.github.yyan115.opentune.data.Settings

    @IgnorableReturnValue
    private fun shell(command: String) =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }

    private fun songs(count: Int) = (1..count).map { number ->
        val file = File(app.filesDir, "events-$number.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        Track(
            "240000$number",
            "Quiet Name $number",
            "Quiet Artist",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000,
            replayGain = -6.0
        )
            .also(app.library::save)
    }

    @Before fun begin() {
        kept = app.settings.state.value
        compose.runOnIdle {
            model.stopPlayback()
            model.settings {
                it.copy(
                    offline = true,
                    welcomeDone = true,
                    setupPending = false,
                    normalization = "off",
                    equalizer = false
                )
            }
        }
        compose.waitUntil(10_000) { model.state.value.settings.offline }
        started = System.currentTimeMillis()
        compose.awaitThePlayer(model)
    }

    /**
     * The player keeps shuffle and repeat from one queue to the next, and for the tests that come
     * after this one.
     */
    private fun shuffleAndRepeatOff() {
        if (model.state.value.playback.shuffle) {
            compose.runOnIdle { model.toggleShuffle() }
            compose.waitUntilWhileThePhoneRuns { !model.state.value.playback.shuffle }
        }
        while (model.state.value.playback.repeat != 0) {
            val before = model.state.value.playback.repeat
            compose.runOnIdle { model.toggleRepeat() }
            compose.waitUntilWhileThePhoneRuns { model.state.value.playback.repeat != before }
        }
    }

    @After fun end() {
        shuffleAndRepeatOff()
        compose.runOnIdle {
            model.stopPlayback()
            model.setSleepTimer(0)
            app.settings.update { kept }
        }
    }

    private fun lines() = app.debugLog.entries().filter { it.at >= started }

    private fun written(category: Category, words: String) {
        val pattern = Regex(words)
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            if (lines().any { it.category == category && pattern.containsMatchIn(it.text) }) return
            Thread.sleep(200)
        }
        fail(
            "No $category line with '$words' in:\n" +
                DebugLog.format(lines(), names = true).joinToString("\n")
        )
    }

    @Test fun playingAndTheControlsAreWrittenDownWithTheirReasons() {
        val songs = songs(5)
        compose.runOnIdle { model.play(songs) }
        compose.waitUntil(25_000) { model.state.value.playback.playing }
        shuffleAndRepeatOff()
        written(Category.QUEUE, "^new queue: 5 songs")
        written(Category.QUEUE, "^queue: 5 songs$")
        written(Category.CTRL, "^change the queue from the app$")
        written(Category.CTRL, "^play or pause from the app$")
        written(Category.AUDIO, "^source: download$")
        written(Category.PLAYER, "^now playing: queue changed$")
        written(Category.PLAYER, "^buffering: ")
        written(Category.PLAYER, "^ready: ")
        written(Category.PLAYER, "^sound starts at 0:0")
        written(Category.AUDIO, "^decoder: ")
        written(Category.AUDIO, "^input format: audio/")
        written(
            Category.AUDIO,
            "^output opened in \\d+ ms: .* from download, sent as (16|24)-bit, mixer, "
        )

        compose.runOnIdle { model.togglePlay() }
        written(Category.PLAYER, "^pause: user request$")
        written(Category.PLAYER, "^sound stops at ")
        // The player says why it plays only when that changes, so the reason is looked for after a
        // pause.
        compose.runOnIdle { model.togglePlay() }
        written(Category.PLAYER, "^play: user request$")
        compose.waitUntil(10_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(10_000) { !model.state.value.playback.playing }
        compose.runOnIdle { model.seek(12_000) }
        written(Category.PLAYER, "^seek from 0:\\d\\d\\.\\d to 0:12\\.0$")
        compose.runOnIdle { model.next() }
        written(Category.CTRL, "^next from the app$")
        written(Category.PLAYER, "^now playing: selected or skipped to$")

        compose.runOnIdle { model.toggleShuffle() }
        written(Category.QUEUE, "^shuffle on$")
        written(Category.QUEUE, "^shuffle: 3 upcoming songs reordered")
        compose.runOnIdle { model.toggleShuffle() }
        written(Category.QUEUE, "^shuffle off: original order restored$")
        compose.runOnIdle { model.toggleRepeat() }
        written(Category.QUEUE, "^repeat one$")
        compose.runOnIdle { model.queue(songs[0]) }
        written(Category.QUEUE, "^added to queue$")
        compose.waitUntil(10_000) { model.state.value.playback.queue.size == 6 }
        compose.runOnIdle { model.removeQueue(5) }
        written(Category.QUEUE, "^removed from queue$")

        compose.runOnIdle { model.settings { it.copy(normalization = "track") } }
        written(Category.SET, "^normalization: off to track$")
        written(Category.AUDIO, "^volume 0\\.50, normalization track$")
        compose.runOnIdle { model.settings { it.copy(equalizer = true) } }
        written(Category.SET, "^equalizer: off to on$")
        written(Category.AUDIO, "^equalizer on$|^equalizer failed")
        compose.runOnIdle { model.setSleepTimer(15) }
        written(Category.APP, "^sleep timer set to 15 min$")
        compose.runOnIdle { model.clearQueue() }
        written(Category.QUEUE, "^queue cleared$")

        val text = DebugLog.format(lines(), names = false).joinToString("\n")
        assertFalse("No name of a song without the switch:\n$text", text.contains("Quiet"))
        assertFalse(
            "No name of a file:\n$text",
            text.contains("events-") || text.contains("/data/")
        )
    }

    @Test fun aSongThatCannotPlayIsAnErrorWithTheDecisionThatFollows() {
        val gone = Track(
            "local:gone",
            "Gone",
            "Nobody",
            localUri = Uri.fromFile(File(app.filesDir, "not-there.flac")).toString(),
            durationMs = 30_000
        )
        app.library.save(gone)
        compose.runOnIdle { model.play(listOf(gone)) }
        written(
            Category.ERROR,
            "^${io.github.yyan115.opentune.data.Fault.PLAYBACK_ERROR.text}: ERROR_CODE_IO_FILE_NOT_FOUND, skipping"
        )
        written(Category.PLAYER, "^playback stopped: no next song$")
        assertFalse(DebugLog.format(lines(), names = true).joinToString("\n").contains("not-there"))
    }

    /** Whether the log gets a line of [category] that matches [words] within [seconds]. */
    private fun seen(category: Category, words: String, seconds: Int): Boolean {
        val pattern = Regex(words)
        val until = System.currentTimeMillis() + seconds * 1_000L
        while (System.currentTimeMillis() < until) {
            if (lines().any {
                    it.category == category && pattern.containsMatchIn(it.text)
                }
            ) {
                return true
            }
            Thread.sleep(200)
        }
        return false
    }

    /**
     * Sets battery saving and waits for the line of the log. Android puts battery saving back at
     * once while the phone is still thought to charge, so the phone is waited for to be unplugged,
     * and the setting is made again when the change was lost.
     */
    private fun batterySaver(on: Boolean) {
        val word = if (on) "on" else "off"
        repeat(3) { attempt ->
            if (on) {
                shell("dumpsys battery unplug")
                val until = System.currentTimeMillis() + 10_000
                while (System.currentTimeMillis() < until &&
                    "AC powered: false" !in String(shell("dumpsys battery"))
                ) {
                    Thread.sleep(250)
                }
            }
            shell("settings put global low_power ${if (on) 1 else 0}")
            if (seen(Category.APP, "^battery saver $word$", seconds = 8)) return
            // The change was lost, so the opposite is set, and the next try makes the change anew.
            shell("settings put global low_power ${if (on) 0 else 1}")
            Thread.sleep(1_000)
        }
        written(Category.APP, "^battery saver $word$")
    }

    @Test fun leavingTheAppBatterySavingAndTheNetworkAreWrittenDown() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        written(Category.APP, "^app in background$")
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        written(Category.APP, "^app in foreground$")
        try {
            batterySaver(on = true)
            batterySaver(on = false)
        } finally {
            shell("settings put global low_power 0")
            shell("dumpsys battery reset")
        }
        // The emulator has Wi-Fi and mobile data. Android uses the Wi-Fi when it found the internet
        // through it, and mobile data when it did not.
        val found = network.kind
        val lost = try {
            network.switchOff()
            written(Category.NET, "^network: none$")
            lines().last { it.category == Category.NET && it.text == "network: none" }.at
        } finally {
            network.restore()
        }
        fun back() = lines().any {
            it.category == Category.NET && it.at >= lost && it.text.startsWith("network: $found")
        }
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until && !back()) Thread.sleep(200)
        assertTrue(
            "No line for $found after the network came back in:\n" +
                DebugLog.format(lines(), names = true).joinToString("\n"),
            back()
        )
    }

    @Test fun requestsAreWrittenDownAndNothingOfTheirParameters() {
        val server = promptServer()
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        try {
            // The client of the app writes a failed request with its host alone. A client that
            // counts the server as TIDAL writes the path as well.
            val tidal = OkHttpClient.Builder().addInterceptor(
                RequestLog({ app.debugLog }, service = { true })
            ).retryOnConnectionFailure(false).build()
            fun get(client: OkHttpClient, path: String) = runCatching {
                client.newCall(Request.Builder().url(server.url(path)).build()).execute().close()
            }
            val _ = get(tidal, "/v1/users/1000000001/favorites?countryCode=ZZ&query=hidden")
            written(Category.TIDAL, "^GET /v1/users/\\{id\\}/favorites answered 200 in \\d+ ms$")
            val _ = get(tidal, "/v1/tracks/42")
            written(Category.TIDAL, "^GET /v1/tracks/\\{id\\} answered 429 in \\d+ ms, wait 7 s$")
            val _ = get(tidal, "/v1/search?query=hidden")
            written(Category.TIDAL, "^GET /v1/search failed after \\d+ ms: ")
            compose.runOnIdle { model.settings { it.copy(offline = false) } }
            compose.waitUntil(10_000) { !app.settings.state.value.offline }
            val _ = get(app.http, "/cover/1000000001.jpg")
            written(Category.NET, "answered 404$")
            val text = DebugLog.format(lines(), names = true).joinToString("\n")
            listOf("1000000001", "hidden", "countryCode", "ZZ", "cover/").forEach {
                assertFalse("$it is in:\n$text", text.contains(it))
            }
        } finally {
            server.shutdown()
        }
    }
}
