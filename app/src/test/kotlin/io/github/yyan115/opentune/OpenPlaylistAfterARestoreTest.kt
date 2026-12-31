package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.deviceRelease
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The page of a playlist of the phone can stay open below Settings. What changes the library
 * meanwhile, such as a restore, shows on it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OpenPlaylistAfterARestoreTest {
    @get:Rule internal val nothingThrown = NothingThrown()

    private val phone by lazy { HealthyPhone() }
    private val library get() = phone.app.library
    private val model get() = phone.model

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    private fun file(number: Int) = Track(
        "local:$number",
        "File $number",
        "Me",
        localUri = "content://media/external/audio/media/$number",
        durationMs = 200_000
    )

    private fun shown(release: Release) =
        model.state.value.opened.of(release.id)?.tracks.orEmpty().map(Track::id)

    // Fixes: Songs missing from an open playlist of the phone after a backup is restored
    // Fixes the kind (table): Songs missing from an open playlist of the phone after a backup is restored
    @Test fun anOpenPlaylistShowsWhatTheLibraryHoldsAfterEveryChange() {
        phone.startOver()
        phone.aside { (1..2).forEach { library.save(file(it)) } }
        phone.finish(model.createPlaylist("Mix", file(1)))
        phone.rest()
        val playlist = library.playlists().single()
        val release = deviceRelease(playlist)
        val backup = Uri.fromFile(File(phone.app.cacheDir, "backup.json"))
        phone.finish(model.exportBackup(backup))
        model.open(release)
        phone.rest()
        phone.finish(model.removeFromPlaylist(release, file(1), 0))
        phone.rest()
        assertEquals(emptyList<String>(), shown(release))

        val changes: List<Pair<List<Int>, () -> Unit>> = listOf(
            listOf(1) to { phone.finish(model.importBackup(backup)) },
            listOf(1, 2) to { phone.aside { library.addToPlaylist(playlist.id, file(2)) } },
            listOf(2) to { phone.aside { library.removeFromPlaylist(playlist.id, "local:1") } }
        )
        changes.forEach { (songs, change) ->
            change()
            phone.rest()
            assertEquals(songs.map { "local:$it" }, shown(release))
        }
    }
}
