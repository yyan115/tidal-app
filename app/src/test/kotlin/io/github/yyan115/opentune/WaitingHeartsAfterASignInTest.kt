package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A saved song that waits for TIDAL stays saved on the screens after the next sign-in. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WaitingHeartsAfterASignInTest {
    @get:Rule internal val nothingThrown = NothingThrown()

    private val phone = HealthyPhone()
    private val model get() = phone.model

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    private fun signIn(number: String) {
        phone.tidal.down = false
        phone.aside { phone.tidal.signIn(number) }
    }

    private fun marked() = phone.app.library.favorites().map { it.id }

    private fun load() {
        model.sync()
        phone.rest()
    }

    private fun signOut() {
        val before = phone.app.account.forgotten.value
        model.signOut()
        phone.until("the sign-out") { phone.app.account.forgotten.value > before }
        phone.rest()
    }

    @Test fun aSaveThatWaitsIsShownAfterEveryWayBack() {
        // The other listener signs in on the way back, or nobody does.
        for (other in listOf(false, true)) {
            phone.startOver()
            signIn("1")
            load()
            phone.tidal.down = true
            phone.jobs += model.favorite(Track("101", "Song 101", "Artist"))
            phone.rest()
            signOut()
            if (other) {
                signIn("2")
                assertEquals("The marks for the other", emptyList<String>(), marked())
                load()
                signOut()
            }
            signIn("1")
            // The connection goes again before the save is sent.
            phone.tidal.down = true
            load()
            val shown = model.state.value.favorites.map { it.id }
            assertTrue("Other listener in between: $other, shown: $shown", "101" in shown)
        }
    }

    /** The removal is the last word of the listener, so the song gets no mark back. */
    @Test fun aRemovalThatWaitsMarksNothing() {
        phone.startOver()
        phone.tidal.accounts.getValue("1").save("101", true)
        signIn("1")
        load()
        phone.tidal.down = true
        phone.jobs += model.favorite(Track("101", "Song 101", "Artist"))
        phone.rest()
        signOut()
        signIn("1")
        assertEquals(emptyList<String>(), marked())
        load()
        assertFalse("101" in phone.tidal.accounts.getValue("1").saved)
        assertFalse("101" in model.state.value.favorites.map { it.id })
    }
}
