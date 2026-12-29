package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.data.BackupManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A backup that holds values which no song has. It can come from another person. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BackupLimitsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val huge = "x".repeat(3_000_000)

    private fun song(id: String = "7") =
        JSONObject().put("id", id).put("title", "Title").put("artist", "Artist")

    private fun restore(playlist: String, songs: List<JSONObject>, plays: List<JSONObject>) {
        val text = JSONObject().put("format", "opentune-backup").put("version", 1).put(
            "playlists",
            JSONArray().put(JSONObject().put("title", playlist).put("tracks", JSONArray(songs)))
        ).put("plays", JSONArray(plays)).toString()
        val _ = BackupManager(app).restore { text.byteInputStream() }
    }

    private fun play(song: JSONObject, at: Long, listened: Long = 1_000) =
        JSONObject().put("track", song).put("playedAt", at).put("listenedMs", listened)

    // Fixes: Crash at every start after restoring a backup with a very long text
    @Test fun aVeryLongTitleLeavesTheLibraryReadable() {
        restore("Mix", listOf(song().put("title", huge)), emptyList())
        val playlist = app.library.playlists().single()
        assertEquals(
            20_000,
            app.library.playlistTracks(playlist.id).single().title.length
        )
    }

    // Fixes the kind (table): Crash at every start after restoring a backup with a very long text
    @Test fun noTextOfABackupMakesARowTooLongToRead() {
        val texts =
            listOf("title", "artist", "album", "albumId", "artistId", "albumArtist", "artwork")
        for (field in texts) {
            app.library.writableDatabase.delete("tracks", null, null)
            restore("Mix $field", listOf(song().put(field, huge)), listOf(play(song(), 5)))
            assertTrue(field, app.library.get("7") != null)
            assertEquals(field, 1, app.library.exportPlays().size)
        }
        restore(
            "Tags",
            listOf(
                song().put(
                    "tags",
                    JSONArray(
                        List(1_000) {
                            huge.take(5_000)
                        }
                    )
                )
            ),
            emptyList()
        )
        assertEquals(16, app.library.get("7")!!.tags.size)
        restore(huge, emptyList(), emptyList())
        assertTrue(app.library.playlists().all { it.title.length <= 20_000 })
    }

    @Test fun aStoredRowThatIsTooLongIsLeftOutAndTheRestIsRead() {
        val playlist = app.library.createPlaylist("Mix")
        restore("Mix", listOf(song("1"), song("2")), emptyList())
        // What an earlier version stored.
        app.library.writableDatabase.execSQL(
            "UPDATE tracks SET payload=? WHERE id='1'",
            arrayOf(song("1").put("title", huge).toString())
        )
        assertEquals(listOf("2"), app.library.playlistTracks(playlist.id).map { it.id })
        assertEquals(null, app.library.get("1"))
        app.library.writableDatabase.execSQL("UPDATE playlists SET title=?", arrayOf(huge))
        assertEquals(100_000, app.library.playlists().single().title.length)
    }

    @Test fun idsAndTimesThatNoSongHasAreNotTaken() {
        val now = System.currentTimeMillis()
        val bad = listOf("", "a/b", "../users/1", "a b", "x".repeat(101), "1?token=2")
        restore(
            "Mix",
            bad.map { song(it) } + song("8"),
            bad.map { play(song(it), 5) } +
                play(song("8"), now + 100_000_000_000, -5) + play(song("9"), -1, Long.MAX_VALUE)
        )
        assertEquals(listOf("8"), app.library.playlists().single().trackIds)
        val plays = app.library.exportPlays()
        assertEquals(listOf("8", "9"), plays.map { it.track.id })
        assertEquals(now + 100_000_000_000, plays[0].playedAt)
        assertEquals(emptySet<String>(), app.library.playedSince(now - HOUR_MS))
        assertEquals(0L, plays[0].listenedMs)
        assertEquals(0L, plays[1].playedAt)
        assertEquals(604_800_000L, plays[1].listenedMs)
    }

    @Test fun thePlaysOfAPhoneWhoseClockWasAheadStayApart() {
        val now = System.currentTimeMillis()
        // Five plays of one song, an hour ahead of this phone, and one of another song in the past.
        val ahead = (0 until 5).map { play(song("8"), now + HOUR_MS + it) }
        val past = play(song("9"), now - 60_000)
        repeat(2) { restore("Mix", listOf(song("8"), song("9")), ahead + past) }
        assertEquals(
            (0 until 5).map { now + HOUR_MS + it } + (now - 60_000),
            app.library.exportPlays().map { it.playedAt }
        )
        assertEquals(
            "A play ahead of the clock keeps no song out of the queue",
            setOf("9"),
            app.library.playedSince(now - HOUR_MS)
        )
    }

    private companion object {
        const val HOUR_MS = 3_600_000L
    }
}
