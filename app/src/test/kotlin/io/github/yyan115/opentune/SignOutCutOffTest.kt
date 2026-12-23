package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.data.Download
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The app can end at any moment of a sign-out: Android stops it, or the battery is empty. The
 * next start then finds an account that is half forgotten.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SignOutCutOffTest {
    private val phone = TwoAccounts()
    private val first = MarkedAccount.first
    private val second = MarkedAccount.second

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    /** Puts something of the first account into every kind of place that a sign-out empties. */
    private fun fill() {
        val app = phone.app
        val songs = (1..3).map { phone.tidal.track(first, it) }
        app.library.setFavorite(songs[0], true)
        app.library.cache(first.number, "albums", "albums ${first.word}")
        app.library.cache("shared", "lyrics:${songs[1].id}", "words ${first.word}")
        app.downloads.list.add(
            listOf(Download(songs[1]), Download(songs[2], failed = true, error = "gone"))
        )
        preferences("search").edit().putString("recent", "[\"${first.word}\"]").commit()
        preferences("playback").edit().putString("source", first.word)
            .putString("queue", JsonCodec.encodeTracks(songs)).commit()
        app.sessions.setScrobbleToken("token-${first.word}")
        app.settings.update { it.copy(scrobble = true) }
    }

    private fun preferences(name: String) =
        phone.app.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun left(another: Boolean) =
        phone.places(first, phone.tidal.sent.size, another).distinct().joinToString("\n")

    // Fixes: Data of a TIDAL account left on the device when the app ends during a sign-out
    // Fixes the kind (table): Data of a TIDAL account left on the device when the app ends during a sign-out
    @Test fun aSignOutThatWasCutOffAtAnyStepGoesOnWithTheNextStart() {
        var step = 0
        var over = false
        var cutOff = 0
        while (!over) {
            phone.signIn(first)
            fill()
            val before = phone.app.account.forgotten.value
            phone.model.signOut()
            over = phone.runTasks(step++) { phone.app.account.forgotten.value > before }
            val began = !phone.tidal.client.signedIn || phone.app.library.leaving() != null
            phone.killAndStartAgain()
            phone.rest()
            if (began) {
                cutOff++
                assertEquals("Signed in after step $step", false, phone.tidal.client.signedIn)
                assertEquals("Left after step $step", "", left(another = false))
            }
            phone.signIn(second)
            assertEquals("Left for the next one after step $step", "", left(another = true))
            phone.signOut()
            assertTrue("The sign-out does not end", step < MOST_STEPS)
        }
        assertTrue("The sign-out was cut off at $cutOff steps only", cutOff > FEWEST_STEPS)
    }

    private companion object {
        const val MOST_STEPS = 200
        const val FEWEST_STEPS = 8
    }
}
