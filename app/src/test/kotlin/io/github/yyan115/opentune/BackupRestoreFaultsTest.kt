package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupException
import io.github.yyan115.opentune.data.BackupManager
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A restore that meets a fault, and a file that is no backup. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BackupRestoreFaultsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun song(number: Int) = """{"id":"$number","title":"Song $number","artist":"A"}"""

    private fun list(title: String, vararg songs: Int) =
        """{"title":"$title","tracks":[${songs.joinToString(",") { song(it) }}]}"""

    private fun backup(playlists: String, plays: Int = 0): ByteArray {
        val played =
            List(plays) { """{"track":${song(it)},"playedAt":${1_000 + it},"listenedMs":5}""" }
        val head = """{"format":"opentune-backup","version":1,"playlists":[$playlists]"""
        return """$head,"plays":[${played.joinToString(",")}]}""".toByteArray()
    }

    private fun lists() = app.library.playlists()
        .associate { it.title to it.trackIds.joinToString(" ") }

    /** A file of which a part can be read, as on a stick that is pulled out. */
    private class Failing(private val bytes: ByteArray, private var left: Int) :
        InputStream() {
        private val input = ByteArrayInputStream(bytes)

        override fun read(): Int {
            if (left-- <= 0) throw IOException("The stick is gone")
            return input.read()
        }

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (left <= 0) throw IOException("The stick is gone")
            return input.read(into, offset, minOf(length, left)).also { left -= maxOf(it, 0) }
        }
    }

    @Test fun aFileThatFailsWhileItIsReadLeavesNoPartOfItself() {
        val bytes = backup(list("Mix", 1, 2), plays = 1_200)
        var opened = 0
        val result = runCatching {
            BackupManager(app).restore {
                if (++opened == 1) {
                    ByteArrayInputStream(bytes)
                } else {
                    Failing(bytes, bytes.size - 2_000)
                }
            }
        }
        val plays = app.library.exportPlays().size
        if (result.isFailure) {
            assertEquals(emptyMap<String, String>(), lists())
            assertEquals(0, plays)
        } else {
            assertEquals(mapOf("Mix" to "1 2"), lists())
            assertEquals(1_200, plays)
        }
    }

    @Test fun aPlaylistThatIsDeletedWhileTheRestoreRunsIsMadeAgain() {
        for ((title, number) in listOf("A" to 1, "B" to 2)) {
            val made = app.library.createPlaylist(title)
            app.library.addToPlaylist(made.id, Track("$number", "Song $number", "A"))
        }
        // The listener deletes the second playlist while the first one is merged.
        app.library.writableDatabase.execSQL(
            "CREATE TRIGGER gone AFTER INSERT ON tracks WHEN NEW.id='3' " +
                "BEGIN DELETE FROM playlists WHERE title='B'; END"
        )
        val bytes = backup("${list("A", 1, 3)},${list("B", 2, 4)}")
        val _ = BackupManager(app).restore { ByteArrayInputStream(bytes) }
        assertEquals(mapOf("A" to "1 3", "B" to "2 4"), lists())
    }

    private fun failureOf(text: String) =
        runCatching { BackupManager(app).restore { text.byteInputStream() } }.exceptionOrNull()

    @Test fun aFileOfAnotherAppIsNoBackupRatherThanADamagedOne() {
        val other = failureOf("""{"playlists":[{"name":"Gym","items":[]}]}""")
        assertEquals("$other", Problem.BACKUP_INVALID, (other as? BackupException)?.problem)
        val damaged = failureOf(
            """{"format":"opentune-backup","version":1,"playlists":[{"tracks":[]}]}"""
        )
        assertTrue("$damaged", damaged is JSONException)
    }
}
