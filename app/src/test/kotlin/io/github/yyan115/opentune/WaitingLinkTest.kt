package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.State
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.TidalLink
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/** A link that waits for the first screens is still there when Android builds the screen again. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WaitingLinkTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private val links = listOf("album/1", "artist/2", "mix/abcdefgh12", "track/3", "video/4")
        .map { "https://tidal.com/$it" }

    private fun opening(address: String?) = Intent(app, MainActivity::class.java)
        .setAction(Intent.ACTION_VIEW).setData(address?.let(Uri::parse))

    // Fixes the kind (table): TIDAL link lost when the screen is built again before the first sign-in ends
    @Test fun everyKindOfLinkWaitsOnAfterTheScreenIsBuiltAgain() {
        val lost = links.filter { address ->
            val first = Robolectric.buildActivity(MainActivity::class.java, opening(address))
                .create()
            val saved = Bundle()
            first.saveInstanceState(saved).destroy()
            val again = Robolectric.buildActivity(MainActivity::class.java, opening(null))
                .create(saved)
            val waiting = ReflectionHelpers.getField<State<TidalLink?>>(
                again.get(),
                "incomingLink\$delegate"
            )
            (waiting.value != TidalLink.parse(address)).also { again.destroy() }
        }
        assertEquals(emptyList<String>(), lost)
    }
}
