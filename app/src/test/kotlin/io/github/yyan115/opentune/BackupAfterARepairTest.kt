package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.addAllToPlaylist
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A repair can keep the places and the plays of a song whose row it lost. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BackupAfterARepairTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun song(number: Int) = Track("$number", "Song $number", "Artist")

    @Test fun aRestoreBringsBackTheSongsThatARepairLost() {
        val listed = (1..10).map(::song)
        val mix = app.library.createPlaylist("Mix")
        val _ = app.library.addAllToPlaylist(listed) { mix }
        // One song was played and stands in no playlist.
        val played = listed + song(11)
        val _ = app.library.importPlays(
            played.mapIndexed { index, it -> LibraryStore.PlayEntry(it, 1_000L + index, 5L) }
        )
        val backup = ByteArrayOutputStream().also(BackupManager(app)::write).toByteArray()
        val _ = app.library.writableDatabase.delete("tracks", "id IN ('2','5','11')", null)
        val _ = BackupManager(app).restore { backup.inputStream() }
        val restored = app.library.playlistTracks(mix.id).map(Track::id)
        assertEquals(listed.map(Track::id), restored)
        val plays = app.library.exportPlays().map { it.track.id }.toSet()
        assertEquals(played.map(Track::id).toSet(), plays)
    }
}
