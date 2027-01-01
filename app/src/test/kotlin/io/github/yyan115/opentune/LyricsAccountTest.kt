package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.LyricsStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the lyrics of a downloaded song say after the account is gone. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LyricsAccountTest {
    @get:Rule(order = 0)
    val codecs = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    // Fixes: Lyrics asking for a connection after a sign-out
    @Test fun lyricsWithoutAnAccountAskForASignIn() {
        val sound = Uri.fromFile(Songs(stage.app.filesDir, 1, 30).file("song-0")).toString()
        stage.model.play(listOf(Track("1", "Song", "Artist", localUri = sound)))
        stage.until("the song plays") { stage.model.state.value.playback.track != null }
        stage.model.loadLyrics()
        stage.until("the lyrics have an answer") {
            stage.model.state.value.lyricsStatus !in
                setOf(LyricsStatus.Idle, LyricsStatus.Loading)
        }
        assertEquals(LyricsStatus.SignedOut, stage.model.state.value.lyricsStatus)
    }

    // Fixes the kind (table): Lyrics asking for a connection after a sign-out
    @Test fun whatIsMissingIsNamedByWhetherThereIsAnAccount() {
        for ((signedIn, wanted) in listOf(false to "SignedOut", true to "Offline")) {
            assertEquals(wanted, LyricsStatus.unavailable(signedIn).name)
        }
    }
}
