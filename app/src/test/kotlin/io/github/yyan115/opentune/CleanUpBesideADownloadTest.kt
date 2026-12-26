package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.CutFileRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/** The clean-up of a start of the app runs beside a download that Android has started already. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CleanUpBesideADownloadTest {
    @Test fun aFileThatADownloadBeginsWhileTheRecordIsReadIsLeftAlone() =
        DownloadStage(segments = true, picked = true, renames = true).use { stage ->
            val files = stage.app.downloadFiles
            val record = ReflectionHelpers.getField<CutFileRecord>(files, "cutFiles")
            val written = runBlocking {
                val rest = CompletableDeferred<Unit>()
                val cleanUp = Thread(files::removeUnfinished)
                // The lock of the record holds the clean-up at the moment in which it reads the
                // record, and the download begins its file in that moment.
                val download = synchronized(record) {
                    cleanUp.start()
                    while (cleanUp.state != Thread.State.BLOCKED) Thread.sleep(1)
                    async(start = CoroutineStart.UNDISPATCHED) {
                        files.create(stage.song.id, "Stop Song.flac", "audio/flac") {
                            it.write(1)
                            rest.await()
                            it.write(2)
                        }
                    }
                }
                cleanUp.join()
                rest.complete(Unit)
                download.await()
            }
            val file = stage.storage.files().single()
            assertEquals(written.uri.toString(), file.uri)
            assertEquals("Stop Song.flac", file.name)
            assertEquals(listOf<Byte>(1, 2), file.bytes.toList())
        }
}
