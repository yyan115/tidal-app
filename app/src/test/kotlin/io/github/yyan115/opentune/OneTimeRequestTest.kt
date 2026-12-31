package io.github.yyan115.opentune

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.State
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/**
 * A request that opened the app is carried out once. A screen that Android builds again, or that is
 * opened from the recent apps, carries none of them out again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OneTimeRequestTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun opening(action: String, address: String? = null) =
        Intent(app, MainActivity::class.java).setAction(action).setData(address?.let(Uri::parse))

    private val requests = mapOf(
        "spoken request" to opening("android.media.action.MEDIA_PLAY_FROM_SEARCH")
            .putExtra(SearchManager.QUERY, "river"),
        "answer of a sign-in" to opening(Intent.ACTION_VIEW, "tidal://login/auth?code=a&state=b"),
        "TIDAL link" to opening(Intent.ACTION_VIEW, "https://tidal.com/album/1"),
        "download notification" to opening(Intent.ACTION_MAIN)
            .putExtra(MainActivity.EXTRA_DOWNLOAD_QUEUE, true),
        "player notification" to opening(MainActivity.ACTION_PLAYER)
    )

    /** Whether the screen has a request that it still has to carry out. */
    private fun takes(screen: MainActivity) = listOf(
        "incomingSearch",
        "incomingCallback",
        "incomingLink",
        "incomingDownloadQueue",
        "incomingPlayer"
    ).any { name ->
        val value = ReflectionHelpers.getField<State<Any?>>(screen, "$name\$delegate").value
        value != null && value != false
    }

    // Fixes the kind (table): Spoken request starting again after a change of the theme or from recent apps
    // Fixes the kind (table): Message about an expired sign-in on every return from recent apps
    @Test fun aScreenThatIsBuiltAgainHoldsNoRequest() {
        val kept = requests.filterValues { request ->
            val screen = Robolectric.buildActivity(MainActivity::class.java, Intent(request))
                .create(Bundle())
            takes(screen.get()).also { screen.destroy() }
        }.keys
        assertEquals(emptySet<String>(), kept)
    }
}
