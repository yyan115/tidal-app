package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The saved songs arrive in parts, and one of them is removed at TIDAL between two parts. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SavedListThatMovesTest {
    @get:Rule internal val nothingThrown = NothingThrown()

    private val phone = HealthyPhone()
    private val model get() = phone.model

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    // Fixes: Saved songs missing after their list changed on TIDAL while it loaded
    // Fixes the kind (table): Saved songs missing after their list changed on TIDAL while it loaded
    @Test fun aRemovalBetweenTwoPartsTakesNoOtherSongAway() {
        for (place in listOf(0, 1, 50, 98, 99)) {
            phone.startOver()
            val account = phone.tidal.accounts.getValue("1")
            account.save("101", true)
            // The last song of the list is the only one of the second part.
            val last = account.saved.last()
            phone.aside {
                phone.tidal.signIn("1")
                // The library marks it, as after a save on the phone.
                phone.app.library.setFavorite(Track(last, "Song $last", "Artist"), true)
            }
            model.sync()
            phone.rest()
            val removed = account.saved[place]
            phone.tidal.afterPart = { account.save(removed, false) }
            model.sync()
            phone.rest()
            val shown = model.state.value.favorites.map { it.id }.toSet()
            assertEquals(
                "Missing after the song at place $place went",
                emptySet<String>(),
                account.saved.toSet() - shown
            )
            val marked = phone.app.library.favorites().map { it.id }
            assertEquals("The mark after the song at place $place went", listOf(last), marked)
            // The list changed after the look that came before it, so the next look loads it again.
            model.foreground(true)
            phone.rest()
            model.foreground(false)
            assertEquals(
                "Shown for good after the song at place $place went",
                account.saved.toSet(),
                model.state.value.favorites.map { it.id }.toSet()
            )
        }
    }
}
