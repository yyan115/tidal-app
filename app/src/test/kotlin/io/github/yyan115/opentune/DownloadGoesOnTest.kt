package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.Downloads
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A queue that waits for a sign-in has no job, because no song can arrive before it. Everything
 * that can change that gives the queue a job at once.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadGoesOnTest {
    private val manager
        get() = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
    private val songs = (1..3).map { Track("291000$it", "Held $it", "Held Artist") }
    private val reason = "problem:SESSION_EXPIRED:401"

    // The jobs of this WorkManager wait for a network that never comes, so none of them runs.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext()
    )

    private fun jobs() = manager.getWorkInfosForUniqueWork(Downloads.WORK).get().count {
        !it.state.isFinished
    }

    private fun DownloadStage.hold() {
        clear()
        manager.cancelUniqueWork(Downloads.WORK).result.get()
        val _ = app.downloads.list.add(songs.map { Download(it) })
        trouble = { request ->
            when (request.url.pathSegments.last()) {
                "sessions" -> null

                "token" -> {
                    val form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    val renewal = "grant_type=refresh_token" in form
                    if (renewal) 400 to """{"error":"invalid_grant"}""" else null
                }

                else -> 401 to "{}"
            }
        }
        run()
        assertEquals(reason, app.downloads.list.next()?.error)
        assertEquals("No job while the queue waits for a sign-in", 0, jobs())
    }

    private fun signIn(app: OpenTuneApp) = runBlocking {
        val login = app.tidal.beginPkce()
        app.tidal.completePkce(login, "tidal://login/auth?code=1&state=${login.state}")
    }

    private val changes = mapOf<String, (OpenTuneApp) -> Unit>(
        "a sign-in" to ::signIn,
        "a start of the app" to { it.downloads.start() },
        "another song" to { it.downloads.add(listOf(songs[0].copy(id = "2910009"))) },
        "the same songs again" to { it.downloads.add(songs) },
        "a cancel of the song with the reason" to { it.downloads.cancel(songs[0].id) }
    )

    // Fixes: Every waiting download failing when the TIDAL session has ended
    @Test fun everythingThatCanEndTheWaitGivesTheQueueAJob() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            for ((what, change) in changes) {
                stage.hold()
                change(stage.app)
                val end = System.currentTimeMillis() + 10_000
                while (jobs() == 0 && System.currentTimeMillis() < end) Thread.sleep(10)
                assertEquals("After $what", 1, jobs())
            }
            stage.trouble = { null }
            stage.run()
            assertTrue(songs.drop(1).all { stage.app.library.get(it.id)?.onDevice == true })
            assertNull(stage.app.downloads.list.next())
        }

    @Test fun aSignInDuringTheRunThatHoldsTheQueueGivesItAJob() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            stage.hold()
            // The run asks with the old session, and the sign-in ends before the run does.
            var signedIn = false
            stage.run { place ->
                if (stage.places[place] == "a request for token" && !signedIn) {
                    signedIn = true
                    signIn(stage.app)
                }
            }
            assertTrue(signedIn)
            val end = System.currentTimeMillis() + 10_000
            while (jobs() == 0 && System.currentTimeMillis() < end) Thread.sleep(10)
            assertEquals(1, jobs())
        }
}
