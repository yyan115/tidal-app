package io.github.yyan115.opentune

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The answer for a link comes while the app is away, and the listener comes back with a tap on a
 * notification. The tap is the later of the two, so it gets what it asks for, and the player that
 * it opens closes again. The screen is drawn as in the app, because the rule of Compose draws the
 * frames itself and would not show in which order a real return learns of the two.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LinkThenNotificationTest {
    private val tidal = FakeTidal().apply {
        pages = { path, _ ->
            """{"title":"Page of $path","rows":[{"modules":[{"id":"text","type":"TEXT_BLOCK",
                "text":"A text"}]}]}"""
        }
    }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val windows = ShownWindows(app)

    /**
     * Android 12L names no active window after the app came back, until the test asks for the
     * windows of the screen.
     */
    private val windowsOfTheScreen = object : ExternalResource() {
        private var flags = 0

        override fun before() {
            flags = instrumentation.uiAutomation.serviceInfo.flags
            set(flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
        }

        override fun after() = set(flags)

        private fun set(flags: Int) {
            val automation = instrumentation.uiAutomation
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(windowsOfTheScreen)

    private lateinit var activity: MainActivity
    private lateinit var model: MainViewModel

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "$what: ${shown()}" }
            Thread.sleep(50)
        }
    }

    private fun shown(): String {
        var page = ""
        instrumentation.runOnMainSync {
            page = windows.page(activity.window.decorView, model.state.value)
        }
        return page
    }

    private fun await(page: String, what: String) = until(what) { shown() == page }

    private fun song(): Track {
        val file = File(app.filesDir, "link-then-notification.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        return Track(
            "local:link-then-notification",
            "Night walk",
            "Somebody",
            localUri = Uri.fromFile(file).toString(),
            durationMs = 30_000
        ).also(app.library::save)
    }

    /** Presses the button that a screen reader reads as [words]. */
    private fun press(words: String, node: AccessibilityNodeInfo? = root()): Boolean {
        if (node == null) return false
        if (node.contentDescription?.toString() == words && node.isVisibleToUser) {
            var at: AccessibilityNodeInfo? = node
            while (at != null && !at.isClickable) at = at.parent
            return at?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        return (0 until node.childCount).any { press(words, node.getChild(it)) }
    }

    private fun root() = instrumentation.uiAutomation.rootInActiveWindow

    private fun back() {
        // Android gives the key to the window with the focus, and a window of the app gets it some
        // moments after its page shows. The full player is a window of its own.
        until("The app has no focus") { root()?.packageName == app.packageName }
        val _ = ScreenOverride.shell("input keyevent KEYCODE_BACK")
    }

    /**
     * Plays a song and leaves the app. With [link] the listener has tapped a link first, whose
     * answer comes while the app is away. Then the tap with [tap] brings the app back, and [then]
     * looks at what it shows.
     */
    private fun comeBack(tap: String, link: Boolean, then: () -> Unit) {
        app.settings.update { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val track = song()
            scenario.onActivity {
                activity = it
                model = ViewModelProvider(it)[MainViewModel::class.java]
            }
            instrumentation.runOnMainSync { model.play(listOf(track)) }
            until("The song does not play") { model.state.value.playback.playing }
            if (link) {
                tidal.hold = "artists/77"
                val view = "-a ${Intent.ACTION_VIEW} -c ${Intent.CATEGORY_BROWSABLE} " +
                    "-d https://tidal.com/artist/77 ${app.packageName}"
                val _ = ScreenOverride.shell("am start $view")
                until("TIDAL is not asked") { tidal.waiting.get() == 1 }
            }
            // Not the Home key: Android drops every other key that comes while it still waits, and
            // the test presses Back soon.
            val _ = ScreenOverride.shell(
                "am start -a ${Intent.ACTION_MAIN} -c ${Intent.CATEGORY_HOME}"
            )
            until("The app stays in front") {
                activity.lifecycle.currentState == Lifecycle.State.CREATED
            }
            if (link) {
                tidal.hold = null
                until("The page of the link does not open") {
                    model.state.value.opened.top != null
                }
            }
            val main = "${app.packageName}/${MainActivity::class.java.name}"
            val _ = ScreenOverride.shell("am start -n $main $tap")
            until("The app does not come back") {
                activity.lifecycle.currentState == Lifecycle.State.RESUMED
            }
            then()
        }
    }

    /** The full player opens, closes again, and shows what was below it. */
    private fun playerCloses(link: Boolean, by: () -> Unit) =
        comeBack("-a ${MainActivity.ACTION_PLAYER}", link) {
            await(ShownPage.PLAYER, "The full player does not open")
            by()
            await(if (link) "Artist" else "Home", "The full player does not close")
        }

    // The tap names what the app was started with, so that the scenario still knows its activity.
    private val downloads = "-a ${Intent.ACTION_MAIN} -c ${Intent.CATEGORY_LAUNCHER} " +
        "--ez ${MainActivity.EXTRA_DOWNLOAD_QUEUE} true"

    private fun downloadQueueShows(link: Boolean) = comeBack(downloads, link) {
        await("Download queue", "The download queue does not show")
        back()
        await("On device", "Back does not lead to the music on the device")
    }

    private fun pressClose() = until("The player has no button to close it") {
        press(app.getString(R.string.player_close))
    }

    @Test fun thePlayerNotificationOpensAPlayerThatClosesByItsButton() =
        playerCloses(link = false, ::pressClose)

    @Test fun afterALinkThatArrivedWhileAwayThePlayerClosesByItsButton() =
        playerCloses(link = true, ::pressClose)

    @Test fun thePlayerNotificationOpensAPlayerThatClosesByBack() = playerCloses(
        link = false,
        ::back
    )

    @Test fun afterALinkThatArrivedWhileAwayThePlayerClosesByBack() = playerCloses(
        link = true,
        ::back
    )

    @Test fun theDownloadNotificationShowsTheDownloadQueue() = downloadQueueShows(link = false)

    @Test fun afterALinkThatArrivedWhileAwayTheDownloadNotificationShowsTheQueue() =
        downloadQueueShows(link = true)
}
