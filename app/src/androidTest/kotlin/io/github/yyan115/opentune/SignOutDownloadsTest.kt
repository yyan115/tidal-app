package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.PartialDownload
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
 * After the listener signed out, nothing downloads: the song that runs stops, the songs that wait
 * leave the queue, and the files that are complete stay. The downloads run in the real WorkManager
 * against a fake TIDAL.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SignOutDownloadsTest {
    private val tidal = FakeTidal()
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
    private val songs = (1..5).map { Track("230010$it", "Sign-out $it", "Queue Artist") }

    @Before fun serveTheStream() {
        screen.runOnIdle {
            model.settings {
                it.copy(offline = false, welcomeDone = true, downloadOnWifi = false)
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
        tidal.hold = null
        songs.forEach { song ->
            app.library.get(song.id)?.localUri?.let {
                val _ = app.downloadFiles.delete(Uri.parse(it))
            }
        }
    }

    private fun until(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError(
                    "After $seconds s: $what. ${list.waiting()} wait, ${list.failed()} failed, " +
                        "${app.downloads.transfer.value} runs"
                )
            }
            Thread.sleep(20)
        }
    }

    private fun saved(song: Track) = app.library.get(song.id)?.onDevice == true

    // Fixes: Downloads still waiting after sign-out
    @Test fun signingOutStopsTheSongThatRunsAndEmptiesTheQueueAndKeepsTheFilesThatAreComplete() {
        app.downloads.add(songs.take(1))
        until("the first song is saved") { saved(songs[0]) }
        // The server holds the second segment, so the second song runs until the sign-out stops it.
        tidal.hold = "seg2"
        app.downloads.add(songs.drop(1))
        until("the second song runs") { PartialDownload.progress(app, songs[1].id) > 0 }
        val streams = tidal.log.count { it.contains("playbackinfopostpaywall") }
        screen.runOnIdle { model.signOut() }
        screen.waitUntil(30_000) { !model.state.value.signedIn }
        assertEquals("No song waits after the sign-out", 0, list.waiting())
        until("the song that ran stops while its data is held") {
            app.downloads.transfer.value == null
        }
        assertEquals("No song failed", 0, list.failed())
        tidal.hold = null
        assertEquals(
            "No song asked for its address after the sign-out",
            streams,
            tidal.log.count { it.contains("playbackinfopostpaywall") }
        )
        assertTrue("The song that was complete stays", saved(songs[0]))
        assertTrue(app.downloadFiles.readable(Uri.parse(app.library.get(songs[0].id)!!.localUri)))
        assertTrue("No other song is saved", songs.drop(1).none(::saved))
        assertEquals(
            "Nothing of the songs that left the queue is kept",
            emptySet<String>(),
            PartialDownload.kept(app) intersect songs.map(Track::id).toSet()
        )
    }
}
