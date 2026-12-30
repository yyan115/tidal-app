package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The limits of the library: how many rows a list holds and how long a text of the cache is read
 * in one piece. Each is tested with nothing, one, the limit itself and one above it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LimitsLibraryTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun store(name: String) = LibraryStore(app, "limits-$name.db")

    private fun track(number: Int, artwork: String? = null) =
        Track("$number", "Title $number", "Artist", artwork = artwork)

    @Test fun aCachedAnswerOfEverySizeAroundAPartComesBack() {
        val library = store("cache")
        val emoji = String(Character.toChars(0x1F600))
        val sizes = listOf(0, 1, 399_999, 400_000, 400_001, 800_000, 800_001)
        val texts = sizes.map { "a".repeat(it) } + ("x".repeat(399_999) + emoji + "tail")
        for ((place, text) in texts.withIndex()) {
            library.cache("account", "kind$place", text)
            assertEquals(
                "text $place of ${text.length} signs",
                text,
                library.cache("account", "kind$place")
            )
        }
    }

    @Test fun songsOfEveryNumberAroundOneRequestAreAllRead() {
        val library = store("songs")
        library.saveAll((1..1_001).map { track(it) })
        for (count in listOf(0, 1, 499, 500, 501, 1_000, 1_001)) {
            val ids = (1..count).map { "$it" }
            assertEquals("$count songs", ids.toSet(), library.songs(ids).map { it.id }.toSet())
        }
    }

    @Test fun picturesOfEveryNumberAroundOneRequestAreAllChanged() {
        val library = store("pictures")
        library.saveAll((1..1_001).map { track(it) })
        for (count in listOf(0, 1, 499, 500, 501, 1_000, 1_001)) {
            val pictures = (1..count).associate { "$it" to "file:///picture-$count.jpg" }
            library.changeArtwork(pictures)
            val changed = library.songs((1..1_001).map { "$it" })
                .count { it.artwork == "file:///picture-$count.jpg" }
            assertEquals("$count songs", count, changed)
        }
        // The clean-up of a start reads the songs by these parts, and one that it missed would lose
        // its picture.
        val artwork = File(app.filesDir, "artwork")
        artwork.mkdirs()
        val files = (1..1_002).map { File(artwork, "picture-$it.jpg") }
        files.forEach { check(it.createNewFile() && it.setLastModified(1_000_000)) }
        library.changeArtwork(
            (1..1_001).associate { "$it" to Uri.fromFile(files[it - 1]).toString() }
        )
        library.removeCoversLeftBefore(System.currentTimeMillis())
        assertEquals(files.dropLast(1).map { it.name }.toSet(), artwork.list().orEmpty().toSet())
    }

    @Test fun theRecentListHoldsThirtyTracks() {
        for (count in listOf(0, 1, 29, 30, 31)) {
            val library = store("recent-$count")
            repeat(count) { library.played(track(it + 1)) }
            assertEquals("$count played", minOf(count, 30), library.recent().size)
        }
    }

    @Test fun theMostPlayedListHoldsTwentyFiveTracksUnlessTheCallerAsksForOther() {
        for (count in listOf(0, 1, 24, 25, 26)) {
            val library = store("top-$count")
            repeat(count) { library.recordPlay(track(it + 1), 1_000L, 5_000L + it) }
            assertEquals("$count played", minOf(count, 25), library.topTracks(0).size)
            for (limit in listOf(0, 1, count, count + 1)) {
                assertEquals(
                    "$count played, limit $limit",
                    minOf(count, limit),
                    library.topTracks(0, limit).size
                )
            }
        }
    }

    @Test fun fiftyScrobblesAreSentAtATimeUnlessTheCallerAsksForOther() {
        for (count in listOf(0, 1, 49, 50, 51)) {
            val library = store("scrobbles-$count")
            repeat(count) { library.queueScrobble(1_000L + it, "payload $it") }
            assertEquals("$count queued", minOf(count, 50), library.pendingScrobbles().size)
            for (limit in listOf(0, 1, count, count + 1)) {
                assertEquals(
                    "limit $limit",
                    minOf(count, limit),
                    library.pendingScrobbles(limit).size
                )
            }
        }
    }

    @Test fun thePictureOfAPlaylistIsOneOfItsFirstTwelveTracks() {
        for (place in listOf(0, 1, 11, 12, 13)) {
            val library = store("cover-$place")
            val playlist = library.createPlaylist("Walk")
            for (number in 1..13) {
                val art = "https://example.org/$number.jpg".takeIf { number == place }
                library.addToPlaylist(playlist.id, track(number, art))
            }
            val cover = library.playlists().single().artwork
            if (place in 1..12) {
                assertEquals("picture on track $place", "https://example.org/$place.jpg", cover)
            } else {
                assertNull("picture on track $place", cover)
            }
        }
    }
}
