package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Playlists of one name in a restore. A playlist is told by its songs here: "1 2" holds the songs
 * 1 and 2.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BackupPlaylistNamesTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private class Case(
        val name: String,
        val phone: List<String>,
        val backup: List<String>,
        val after: List<String>
    )

    private fun songs(list: String) = list.split(' ').filter(String::isNotEmpty)

    private fun put(lists: List<String>) {
        app.library.playlists().forEach { app.library.deletePlaylist(it.id) }
        for (list in lists) {
            val playlist = app.library.createPlaylist("Mix")
            songs(list).forEach {
                app.library.addToPlaylist(playlist.id, Track(it, "Song $it", "Artist"))
            }
        }
    }

    private fun backupOf(lists: List<String>): String = lists.joinToString(
        prefix = """{"format":"opentune-backup","version":1,"playlists":[""",
        postfix = "]}"
    ) { list ->
        songs(list).joinToString(prefix = """{"title":"Mix","tracks":[""", postfix = "]}") {
            """{"id":"$it","title":"Song $it","artist":"Artist"}"""
        }
    }

    private fun restored(backup: List<String>): List<String> {
        val text = backupOf(backup)
        val _ = BackupManager(app).restore { text.byteInputStream() }
        return app.library.playlists().map { it.trackIds.joinToString(" ") }.sorted()
    }

    // Fixes: Two playlists of one name joined into one by a restore
    @Test fun twoPlaylistsOfOneNameStayTwo() {
        put(emptyList())
        assertEquals(listOf("1 2", "3"), restored(listOf("1 2", "3")))
        assertEquals(
            "A second restore adds nothing",
            listOf("1 2", "3"),
            restored(listOf("1 2", "3"))
        )
    }

    // Fixes the kind (table): Two playlists of one name joined into one by a restore
    @Test fun eachPlaylistOfTheBackupKeepsItsOwnList() {
        val cases = listOf(
            Case(
                "both are on the phone",
                listOf("1 2", "3"),
                listOf("1 2", "3"),
                listOf("1 2", "3")
            ),
            Case("one is left", listOf("3"), listOf("1 2", "3"), listOf("1 2", "3")),
            Case(
                "one is left, the other order",
                listOf("1 2"),
                listOf("3", "1 2"),
                listOf("1 2", "3")
            ),
            Case(
                "one of the phone holds both",
                listOf("1 2"),
                listOf("1", "2"),
                listOf("1 2", "2")
            ),
            Case("another of the name", listOf("9"), listOf("1", "2"), listOf("1", "2", "9")),
            Case(
                "one shares a song with both",
                listOf("1 2", "1"),
                listOf("1", "1 2"),
                listOf("1", "1 2")
            ),
            Case("two empty ones", emptyList(), listOf("", ""), listOf("", "")),
            Case(
                "an empty one and one with songs",
                listOf("", "1"),
                listOf("1", ""),
                listOf("", "1")
            ),
            Case("one in the backup adds to its name", listOf("1"), listOf("1 2"), listOf("1 2")),
            Case("one in the backup, another song", listOf("7"), listOf("8"), listOf("7 8")),
            Case(
                "one in the backup, two on the phone",
                listOf("1", "2 3"),
                listOf("3"),
                listOf("1", "2 3")
            )
        )
        for (case in cases) {
            put(case.phone)
            assertEquals(case.name, case.after, restored(case.backup))
            assertEquals(case.name + ", restored twice", case.after, restored(case.backup))
        }
    }
}
