package io.github.yyan115.opentune

import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val WIFI_QUALITY = "HI_RES_LOSSLESS"
private const val MOBILE_QUALITY = "LOW"

/**
 * A song is asked for in the quality of the network that it loads over, also when the player got
 * it ready on another network or with another setting.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QualityFollowsNetworkTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val tidal by lazy {
        val tone = Songs(folder.newFolder(), count = 1, seconds = 60)
        StreamingTidal(tone.file(tone.tracks[0].id).readBytes())
    }

    @Before fun connect() {
        tidal.connect(stage.app)
        stage.app.settings.update {
            it.copy(quality = AudioQuality.HI_RES_LOSSLESS, mobileQuality = AudioQuality.LOW)
        }
    }

    private fun network(transport: Int, costs: Boolean) = stage.onNetwork(listOf(transport), costs)

    private fun wifi() = network(TRANSPORT_WIFI, costs = false)

    private fun mobile() = network(TRANSPORT_CELLULAR, costs = true)

    private fun asked(song: Track, quality: String) = "${song.id} $quality" in tidal.asked

    /** The quality of the file of [song] that the player read last. */
    private fun reads(song: Track) = tidal.read.last { it.startsWith(song.id) }.substringAfter(' ')

    /** Plays [songs] and waits until the player has the second one ready as well. */
    private fun listen(songs: List<Track>, quality: String) {
        stage.play(songs)
        stage.until("the next song is ready") {
            "${songs[1].id} $quality" in tidal.read
        }
    }

    /**
     * Takes the audio of [songs] out of the cache, as of songs that the player has read in part
     * only. A song that the phone holds whole keeps its address on mobile data.
     */
    private fun dropped(vararg songs: Track) = songs.forEach { song ->
        val cache = stage.app.sources.streamingCache
        cache.keys.filter { it.endsWith("/${song.id}") }.forEach(cache::removeResource)
    }

    private fun goTo(place: Int, song: Track, quality: String) {
        stage.player.seekTo(place, 0)
        stage.until("$quality is heard of ${song.title}") {
            stage.player.currentMediaItemIndex == place && stage.player.currentPosition > 500 &&
                "${song.id} $quality" in tidal.read && reads(song) == quality
        }
    }

    // Fixes: Songs prepared on Wi-Fi loading in the Wi-Fi quality on mobile data
    @Test fun theNextSongAndASongThatPlayedGetTheQualityOfMobileData() {
        wifi()
        val songs = StreamingTidal.songs(3)
        listen(songs, WIFI_QUALITY)
        goTo(1, songs[1], WIFI_QUALITY)
        stage.until("the third song is ready") { "${songs[2].id} $WIFI_QUALITY" in tidal.read }
        dropped(songs[0], songs[2])
        mobile()
        stage.until("the third song is asked for again") { asked(songs[2], MOBILE_QUALITY) }
        assertFalse("The song that plays goes on", asked(songs[1], MOBILE_QUALITY))
        goTo(2, songs[2], MOBILE_QUALITY)
        goTo(0, songs[0], MOBILE_QUALITY)
    }

    // Fixes the kind (table): Songs prepared on Wi-Fi loading in the Wi-Fi quality on mobile data
    @Test fun everyChangeOfNetworkOrSettingReachesTheSongsThatWait() {
        val changes = listOf<Triple<String, () -> Unit, () -> String>>(
            Triple("mobile data to Wi-Fi", ::wifi, { WIFI_QUALITY }),
            Triple("Wi-Fi to mobile data", ::mobile, { MOBILE_QUALITY }),
            Triple("the mobile setting", {
                stage.app.settings.update { it.copy(mobileQuality = AudioQuality.HIGH) }
            }, { "HIGH" })
        )
        mobile()
        var before = MOBILE_QUALITY
        for ((number, change) in changes.withIndex()) {
            val (what, apply, quality) = change
            val songs = StreamingTidal.songs(2, from = number * 2)
            listen(songs, before)
            dropped(songs[1])
            apply()
            before = quality()
            stage.until("$what: the next song is asked for again") { asked(songs[1], before) }
            goTo(1, songs[1], before)
            dropped(songs[0])
            goTo(0, songs[0], before)
        }
    }

    /** The player reads the next song already near the end of one, which the change leaves. */
    @Test fun aChangeNearTheEndLeavesTheStepToTheNextSong() {
        wifi()
        val songs = StreamingTidal.songs(2)
        listen(songs, WIFI_QUALITY)
        stage.player.seekTo(52_000)
        stage.until("the end is near") { stage.player.currentPosition > 52_500 }
        mobile()
        stage.until("the next song plays") { stage.player.currentMediaItemIndex == 1 }
        assertFalse(asked(songs[1], MOBILE_QUALITY))
        dropped(songs[0])
        goTo(0, songs[0], MOBILE_QUALITY)
    }

    /** With more than ten seconds left the next song is opened anew. */
    @Test fun aChangeSomeSecondsBeforeTheEndStillReachesTheNextSong() {
        wifi()
        val songs = StreamingTidal.songs(2)
        listen(songs, WIFI_QUALITY)
        stage.player.seekTo(46_000)
        stage.until("twelve seconds are left") { stage.player.currentPosition > 46_500 }
        dropped(songs[1])
        mobile()
        stage.until("the next song is asked for again") { asked(songs[1], MOBILE_QUALITY) }
    }

    // Fixes: Wi-Fi audio quality used on a phone hotspot, and mobile quality on a network cable
    // Fixes the kind (table): Wi-Fi audio quality used on a phone hotspot, and mobile quality on a network cable
    @Test fun whetherTheNetworkCostsDataDecidesAndNotItsKind() {
        val networks = listOf(
            Triple(TRANSPORT_WIFI, false, WIFI_QUALITY),
            Triple(TRANSPORT_WIFI, true, MOBILE_QUALITY),
            Triple(TRANSPORT_ETHERNET, false, WIFI_QUALITY),
            Triple(TRANSPORT_ETHERNET, true, MOBILE_QUALITY),
            Triple(TRANSPORT_CELLULAR, true, MOBILE_QUALITY),
            Triple(TRANSPORT_CELLULAR, false, WIFI_QUALITY)
        )
        val heard = networks.mapIndexed { number, (transport, costs, _) ->
            network(transport, costs)
            val song = StreamingTidal.songs(1, from = number)
            stage.play(song)
            stage.until("the song is read") { tidal.read.any { it.startsWith(song[0].id) } }
            reads(song[0])
        }
        assertEquals(networks.map { it.third }, heard)
    }
}
