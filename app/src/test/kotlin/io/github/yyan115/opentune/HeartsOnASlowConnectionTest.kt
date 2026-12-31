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

/**
 * A song is saved and removed again while the answer to the first change is on its way, and it is
 * changed at TIDAL meanwhile. The phone sends what the listener did last.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class HeartsOnASlowConnectionTest {
    @get:Rule internal val nothingThrown = NothingThrown()

    private val phone = HealthyPhone()
    private val model get() = phone.model
    private val song = Track("101", "Song 101", "Artist")

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    private fun shown() = model.state.value.favorites.any { it.id == song.id }

    private fun tap() {
        val on = !shown()
        phone.jobs += model.favorite(song)
        phone.until("the heart on the screen") { shown() == on }
    }

    // Fixes: Change of a saved song lost while an earlier one was on its way to TIDAL
    // Fixes the kind (table): Change of a saved song lost while an earlier one was on its way to TIDAL
    @Test fun whatWasDoneLastReachesTidalAfterASlowAnswer() {
        // The number of taps while the first answer is on its way, after a change at TIDAL that
        // turned the song around. Each tap after an even number leaves it where the first one did.
        for (later in listOf(2, 4)) {
            for (first in listOf(true, false)) {
                phone.startOver()
                val account = phone.tidal.accounts.getValue("1")
                if (!first) account.save(song.id, true)
                phone.aside { phone.tidal.signIn("1") }
                model.sync()
                phone.rest()
                phone.tidal.holding = true
                tap()
                phone.settle()
                account.save(song.id, !first)
                repeat(later) { tap() }
                phone.tidal.release()
                phone.rest()
                assertEquals(
                    "After ${later + 1} taps, the first of which turned it ${if (first) "on" else "off"}",
                    first,
                    song.id in account.saved
                )
                assertEquals(first, shown())
            }
        }
    }

    /** A refusal answers one change, and says nothing of the one that the listener made since. */
    // Fixes: Change of a saved song lost while an earlier one was on its way to TIDAL
    @Test fun theRefusalOfAnEarlierSaveTakesNoLaterHeartAway() {
        phone.startOver()
        phone.aside { phone.tidal.signIn("1") }
        model.sync()
        phone.rest()
        phone.tidal.refusals.set(1)
        phone.tidal.holding = true
        tap()
        phone.settle()
        repeat(2) { tap() }
        phone.tidal.release()
        phone.rest()
        assertEquals(true, song.id in phone.tidal.accounts.getValue("1").saved)
        assertEquals(true, shown())
        assertEquals("The mark on the phone", true, phone.app.library.isFavorite(song.id))
    }

    /** A heart without its change would never reach TIDAL, and the next load would take it away. */
    // Fixes: Change of a saved song lost while an earlier one was on its way to TIDAL
    @Test fun aHeartIsKeptTogetherWithItsChangeOrNotAtAll() {
        phone.startOver()
        phone.aside { phone.tidal.signIn("1") }
        model.sync()
        phone.rest()
        val library = phone.app.library
        library.writableDatabase.execSQL(
            "CREATE TRIGGER full BEFORE INSERT ON pending_favorites " +
                "BEGIN SELECT RAISE(ABORT,'full'); END"
        )
        phone.finish(model.favorite(song))
        phone.rest()
        assertEquals(emptyMap<String, Boolean>(), library.pendingFavorites("1"))
        assertEquals("The mark on the phone", false, library.isFavorite(song.id))
    }
}
