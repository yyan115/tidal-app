package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.deviceRelease
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What a listener changes on the phone is done at once, also while TIDAL has not answered a change
 * that was made before.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PhoneChangesWhileTidalIsSlowTest {
    @get:Rule internal val nothingThrown = NothingThrown()

    private val phone = HealthyPhone()
    private val model get() = phone.model
    private val library get() = phone.app.library
    private val own = (1..3).map {
        Track("local:$it", "File $it", "Me", localUri = "content://media/external/audio/media/$it")
    }

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    private fun onThePhone() = library.playlists().associate { it.title to it.trackIds }

    private fun release(title: String) =
        deviceRelease(library.playlists().first { it.title == title })

    private fun openPage(release: Release) {
        model.open(release)
        phone.until("the page of ${release.title}") {
            model.state.value.opened.of(release.id)?.loading == false
        }
    }

    /** A change at TIDAL names the version that it was made on, so two of a playlist take turns. */
    @Test fun twoSongsForOnePlaylistOfTidalBothArrive() {
        phone.startOver()
        val server = phone.tidal.accounts.getValue("1")
        val id = server.add("Theirs", listOf("102"))
        phone.aside { phone.tidal.signIn("1") }
        model.sync()
        phone.rest()
        val list = model.state.value.playlists.first { it.title == "Theirs" }
        phone.tidal.holding = true
        for (song in listOf("101", "103")) {
            phone.jobs += model.addToPlaylist(list, Track(song, "Song $song", "Artist"))
        }
        phone.settle()
        phone.tidal.release()
        phone.rest()
        assertEquals(listOf("102", "101", "103"), server.playlists.getValue(id).songs)
    }

    // Fixes: Songs added late to a playlist of the phone while TIDAL is slow to answer
    // Fixes the kind (table): Songs added late to a playlist of the phone while TIDAL is slow to answer
    @Test fun noChangeOnThePhoneWaitsForTidal() {
        val song = Track("101", "Song 101", "Artist")
        val theirs: List<Pair<String, (Release) -> Job>> = listOf(
            "add" to { list -> model.addToPlaylist(list, song) },
            "remove" to { list -> model.removeFromPlaylist(list, song.copy(id = "102"), 0) },
            "rename" to { list -> model.renamePlaylist(list, "Renamed") },
            "delete" to { list -> model.deletePlaylist(list) },
            "create" to { _ -> model.createCloudPlaylist("New") },
            "heart" to { _ -> model.favorite(song) }
        )
        for ((name, change) in theirs) {
            phone.startOver()
            val tidal = phone.tidal
            val _ = tidal.accounts.getValue("1").add("Theirs", listOf("102", "103"))
            phone.aside {
                own.forEach(library::save)
                tidal.signIn("1")
            }
            model.sync()
            phone.rest()
            phone.finish(model.createPlaylist("Mine", own[0]))
            phone.rest()
            val list = model.state.value.playlists.first { it.title == "Theirs" }
            tidal.holding = true
            val waits = change(list)
            phone.settle()

            phone.finish(model.addToPlaylist(release("Mine"), own[1]))
            phone.finish(model.addToPlaylist(release("Mine"), own[2]))
            openPage(release("Mine"))
            phone.finish(model.moveInPlaylist(release("Mine"), 2, -1))
            phone.finish(model.removeFromPlaylist(release("Mine"), own[0], 0))
            phone.finish(model.renamePlaylist(release("Mine"), "Still mine"))
            phone.finish(model.createPlaylist("Second", own[0]))
            phone.finish(model.favorite(own[1]))
            assertEquals(
                "While TIDAL has not answered the $name",
                mapOf("Still mine" to listOf("local:3", "local:2"), "Second" to listOf("local:1")),
                onThePhone()
            )
            val files = library.favorites().filter { it.isFile }.map { it.id }
            assertEquals(listOf("local:2"), files)
            tidal.release()
            phone.until("the end of the $name") { waits.isCompleted }
            phone.rest()
        }
    }
}
