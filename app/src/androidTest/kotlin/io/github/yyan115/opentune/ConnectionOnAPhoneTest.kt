package io.github.yyan115.opentune

import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** What the screens do with the network of Android and with the screen of Android being away. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ConnectionOnAPhoneTest {
    @get:Rule(order = -4)
    val network = RealNetwork()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -5)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    private val fake = FakeTidal()
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(fake).around(screen)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]

    @Before fun prepare() {
        screen.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, theme = "dark") }
        }
    }

    private fun there(text: String) =
        screen.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun shows(list: String, text: String) = runCatching {
        screen.onNodeWithTag(list).performScrollToNode(hasText(text))
    }.isSuccess

    private fun song(id: Int) =
        """{"id":$id,"title":"Song $id","duration":100,"artist":{"id":1,"name":"Someone"}}"""

    // The loss and the return of the network are told to the app by Android itself.
    @Test fun whatDidNotLoadLoadsWhenThePhoneIsBackOnTheNetwork() {
        val rows = """{"id":"songs","type":"TRACK_LIST","title":"Songs","pagedList":{
            "dataApiPath":"pages/data/more","totalNumberOfItems":1,"items":[${song(31)}]}}"""
        val page = """{"title":"Page","rows":[{"modules":[$rows]}]}"""
        fake.pages = { path, _ -> page.takeIf { path == "pages/data/mine" } }
        fake.playlists += "mine"
        fake.owned += "mine"
        fake.playlistItems["mine"] = CopyOnWriteArrayList(listOf(11))
        fake.refuse = "mine" to 404
        val retry = app.getString(R.string.action_retry)
        screen.runOnIdle { model.openPage(PageRoute.path("pages/data/mine", "Page")) }
        screen.waitUntil(20_000) { there(retry) }
        screen.runOnIdle {
            model.open(Release("mine", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = "9"))
        }
        screen.waitUntil(20_000) { model.state.value.opened.release?.error != null }
        fake.refuse = null
        network.switchOff()
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        screen.waitUntil(30_000) { connectivity.activeNetwork == null }
        network.restore()
        // On a small screen the songs are below the edge, so the list is scrolled to them.
        screen.waitUntil(30_000) { shows("detail-list", "Song 11") }
        screen.runOnIdle { model.closeDetail() }
        screen.waitUntil(30_000) { shows("page-list", "Song 31") }
    }

    /** Waits for [done] while the screen is away, where Compose has nothing to wait for. */
    private fun await(what: String, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!done()) {
            assertTrue(what, SystemClock.elapsedRealtime() < end)
            Thread.sleep(50)
        }
    }

    private fun <T> onMain(read: () -> T): T {
        var result: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = read() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test fun theScreenReadsNothingFromThePlayerWhileItIsAway() {
        val file = File(app.filesDir, "screen-away.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open("night-walk.flac")
            .use { input -> file.outputStream().use(input::copyTo) }
        val track = Track(
            "local:screen-away",
            "Night Walk",
            "Away",
            durationMs = 30_000,
            localUri = Uri.fromFile(file).toString()
        )
        app.library.save(track)
        val main = onMain { model }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val player = onMain { MediaController.Builder(context, token).buildAsync() }
            .get(20, TimeUnit.SECONDS)
        try {
            screen.runOnIdle { main.play(listOf(track), 0, "", shuffle = false) }
            screen.waitUntil(20_000) { outputs.playedMs() > 500 && main.position.value > 500 }
            screen.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            val left = main.position.value
            val heard = outputs.playedMs()
            await("The song plays on") { outputs.playedMs() > heard + 4_000 }
            // One reading can be on its way when the screen leaves.
            assertTrue("Read while away", main.position.value - left < 2_000)
            screen.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            screen.waitUntil(20_000) {
                outputs.playedMs() > heard + 4_000 && main.position.value > left + 3_000
            }
        } finally {
            onMain { player.release() }
            file.delete()
        }
    }
}
