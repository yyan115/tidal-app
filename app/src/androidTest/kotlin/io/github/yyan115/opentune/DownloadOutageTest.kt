package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * A queue whose songs cannot arrive for now keeps all of them. Its page says why, once, and the
 * songs arrive after the sign-in or after the outage. The downloads run in the real WorkManager
 * against a fake TIDAL.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadOutageTest {
    private val tidal = FakeTidal(signedIn = false)
    private val screen = createAndroidComposeRule<MainActivity>()

    // The fake takes the place of the client first, because the view model reads the client when
    // the screen starts.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tidal).around(LibraryCleanup())
        .around(EmptyDownloadQueue()).around(screen)

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val list get() = app.downloads.list
    private val songs = (1..4).map { Track("292000$it", "Outage $it", "Queue Artist") }

    @Before fun serveTheStream() {
        app.sessions.clearPkce()
        app.downloads.waitScale = 0.0
        screen.runOnIdle {
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupShown = true,
                    downloadOnWifi = false
                )
            }
        }
        val segments = FlacSegments("cover-b.flac")
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio += mapOf(
            "init.mp4" to segments.initialization,
            "seg1.m4s" to segments.first,
            "seg2.m4s" to segments.second
        )
    }

    @After fun removeTheFiles() {
        tidal.refuse = null
        app.sessions.clearPkce()
        songs.forEach { song ->
            app.library.get(song.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
        }
    }

    private fun signIn() {
        val login = screen.runOnIdle { model.beginBrowserLogin() }
        screen.runOnIdle {
            model.completeBrowserLogin("tidal://login/auth?code=abc123&state=${login.state}")
        }
        screen.waitUntil(30_000) { model.state.value.signedIn }
    }

    private fun jobsEnded() = WorkManager.getInstance(app)
        .getWorkInfosForUniqueWork(Downloads.WORK).get().all { it.state.isFinished }

    /** The page of the queue says [reason] with one song, and every song waits. */
    private fun assertStandsStill(reason: String) {
        assertEquals("Songs that wait", songs.map { it.id }, list.rows(0, 10).map { it.track.id })
        assertEquals("Songs that failed", 0, list.failed())
        // The page opens as from the notification of a download, whatever page the app is on.
        screen.activity.startActivity(
            Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .putExtra(MainActivity.EXTRA_DOWNLOAD_QUEUE, true)
        )
        screen.waitUntil(10_000) {
            runCatching { screen.onNodeWithTag("download-queue").assertIsDisplayed() }.isSuccess
        }
        // Both counts in one look, so that the page does not change between them.
        screen.waitUntil(10_000) {
            screen.onAllNodesWithText(reason).fetchSemanticsNodes().size == 1 &&
                screen.onAllNodes(hasText("Queued")).fetchSemanticsNodes().size == songs.size - 1
        }
    }

    private fun assertEverySongArrives() {
        screen.waitUntil(90_000) { list.waiting() == 0 }
        assertTrue(songs.all { app.library.get(it.id)?.onDevice == true })
        assertEquals("Songs that failed", 0, list.failed())
    }

    // Fixes: Every waiting download failing when the TIDAL session has ended
    @Test fun theDownloadsWaitForTheSignInAndGoOnAfterIt() {
        // The session of the listener who queued the songs has ended, and the library knows who
        // that was. Without that record the songs of an earlier test would be forgotten.
        app.library.changeListener(tidal.userId, another = false)
        app.downloads.add(songs)
        screen.waitUntil(30_000) { list.held() && jobsEnded() }
        assertStandsStill("Sign in to TIDAL to continue")
        signIn()
        assertEverySongArrives()
    }

    // Fixes: Waiting downloads failing one after another during an outage of TIDAL
    @Test fun theDownloadsWaitForTheEndOfAnOutageAndGoOnByThemselves() {
        signIn()
        tidal.refuse = "playbackinfopostpaywall" to 503
        app.downloads.add(songs)
        screen.waitUntil(30_000) { list.held() && app.downloads.transfer.value == null }
        assertStandsStill("TIDAL is temporarily unavailable.")
        tidal.refuse = null
        assertEverySongArrives()
    }

    @Test fun theListenerWhoOpensTheAppTriesTheQueueAndATurnOfThePhoneDoesNot() {
        signIn()
        tidal.refuse = "playbackinfopostpaywall" to 503
        app.downloads.add(songs)
        screen.waitUntil(30_000) { list.held() && app.downloads.transfer.value == null }
        // A job that Android starts again keeps its number, and one that takes its place has
        // another one.
        val waiting = job()
        screen.activityRule.scenario.recreate()
        assertTrue("The screen is built again", AppThreads.awaitFree())
        assertEquals("After a turn of the phone", waiting, job())
        screen.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // The job has just gone into a wait, so that it does not start by itself while the app is
        // opened, and only the opening ends the wait.
        screen.waitUntil(60_000) { waitsForAWhile() }
        screen.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        screen.waitUntil(10_000) { job() != waiting }
        tidal.refuse = null
        assertEverySongArrives()
    }

    private fun job() = unfinished()?.id

    private fun unfinished() = WorkManager.getInstance(app)
        .getWorkInfosForUniqueWork(Downloads.WORK).get().singleOrNull { !it.state.isFinished }

    private fun waitsForAWhile() = unfinished()?.let {
        it.state == WorkInfo.State.ENQUEUED &&
            it.nextScheduleTimeMillis - System.currentTimeMillis() >= 5_000
    } == true
}
