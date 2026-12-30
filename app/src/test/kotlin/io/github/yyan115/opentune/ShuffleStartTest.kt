package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The song that a shuffle starts with while Avoid repeats is on. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ShuffleStartTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val songs by lazy { stage.songs(20) }

    @Before fun avoidRepeats() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 60) }
    }

    @After fun allowRepeats() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
    }

    private fun playedNow(tracks: List<Track>) = tracks.forEach {
        stage.app.library.save(it)
        stage.app.library.recordPlay(it, 60_000)
    }

    /** Taps the Shuffle button of a list and gives the song that starts. */
    private fun shuffle(list: List<Track>): String {
        stage.model.stopPlayback()
        stage.until("the queue is empty") { stage.player.mediaItemCount == 0 }
        stage.model.playTracks(list, shuffle = true)
        stage.until("the shuffled list") { stage.player.mediaItemCount == list.size }
        return stage.player.currentMediaItem!!.mediaId
    }

    // Fixes: Shuffle starting with a song that played lately with Avoid repeats on
    @Test fun aShuffleStartsWithTheSongThatDidNotPlayLately() {
        playedNow(songs.drop(1))
        repeat(5) { assertEquals(songs[0].id, shuffle(songs)) }
    }

    // Fixes the kind (table): Shuffle starting with a song that played lately with Avoid repeats on
    @Test fun eachShuffleStartsWithAFreshSongWhicheverSongIsFresh() {
        for (fresh in listOf(0, 7, songs.lastIndex)) {
            stage.app.library.clearHistory()
            playedNow(songs - songs[fresh])
            assertEquals("song $fresh is fresh", songs[fresh].id, shuffle(songs))
        }
    }

    @Test fun aListWhoseSongsAllPlayedLatelyIsShuffledAllTheSame() {
        playedNow(songs)
        val starts = List(12) { shuffle(songs) }.toSet()
        assert(starts.size > 1) { "Every shuffle started with the same song: $starts" }
    }
}
