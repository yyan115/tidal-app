package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadTurns
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.data.Downloads
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/**
 * A job of the download queue takes the place of the one before it. Android can start the one
 * before in that moment and stops it right after, so it must take no song.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadReplacedJobTest {
    private val context get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val other = Track("2700101", "Other Song", "Other Artist")

    // The jobs of this WorkManager wait for a network that never comes, so the test starts them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(context)

    private fun job(): UUID = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(Downloads.WORK).get().single { !it.state.isFinished }.id

    private fun begin(app: OpenTuneApp, job: UUID) = runBlocking {
        TestListenableWorkerBuilder<DownloadWorker>(app).setId(job).build().doWork()
    }

    /** What queues another job while the first one waits for Android. */
    private val replacements = mapOf<String, (OpenTuneApp) -> Unit>(
        "another song is added" to { it.downloads.add(listOf(other)) },
        "a list is added" to { app ->
            app.downloads.add((1..3).map { other.copy(id = "270020$it") })
        },
        "a download of an earlier version moves in" to { it.downloads.takeOver(other) },
        "the switch for mobile data is changed and changed back" to { app ->
            for (wifiOnly in listOf(true, false)) {
                app.settings.update { it.copy(downloadOnWifi = wifiOnly) }
                // The app calls this after each change of the switch, on a thread of its own.
                ReflectionHelpers.getField<DownloadTurns>(app.downloads, "turns").wake()
            }
        }
    )

    // Fixes: Download stopped and started again when another song was added at its start
    // Fixes the kind (table): Download stopped and started again when another song was added at its start
    @Test fun aJobThatWasReplacedBeforeItBeganTakesNoSong() =
        DownloadStage(segments = true, picked = false, renames = true).use { stage ->
            val wrong = replacements.mapNotNull { (what, replace) ->
                stage.clear()
                stage.app.downloads.add(listOf(stage.song))
                val replaced = job()
                replace(stage.app)
                assertNotEquals(what, replaced, job())
                val _ = begin(stage.app, replaced)
                val taken = stage.sent > 0 || !stage.waits
                val _ = begin(stage.app, job())
                assertTrue("The last job saves the song when $what", stage.saved)
                what.takeIf { taken }
            }
            assertEquals("The replaced job took the song", emptyList<String>(), wrong)
        }
}
