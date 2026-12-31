package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.playback.holds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A change of the network or of the quality takes the address from the songs that wait. None of
 * them goes silent for that: a song that the phone holds needs no request, and a song whose new
 * address does not come keeps the one that it had.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongsStayThroughAChangeOfNetworkTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private var seconds = 60
    private val tidal by lazy {
        val tone = Songs(folder.newFolder(), count = 1, seconds = seconds)
        StreamingTidal(tone.file(tone.tracks[0].id).readBytes())
    }

    /** Starts on Wi-Fi with songs of [length] seconds. */
    private fun begin(length: Int = 60) {
        seconds = length
        tidal.connect(stage.app)
        stage.app.settings.update {
            it.copy(quality = AudioQuality.HI_RES_LOSSLESS, mobileQuality = AudioQuality.LOW)
        }
        wifi()
    }

    private fun songs(count: Int) = StreamingTidal.songs(count, seconds = seconds)

    private fun network(network: PhoneNetwork) {
        network.use(stage.app)
        stage.pass(100)
    }

    private fun wifi() = network(PhoneNetwork.WIFI)

    private fun mobile() = network(PhoneNetwork.MOBILE)

    private fun lose() {
        tidal.gone = true
        network(PhoneNetwork.NONE)
    }

    private fun heard(place: Int, what: String) = stage.until(what) {
        stage.player.currentMediaItemIndex == place && stage.player.isPlaying &&
            stage.player.currentPosition > 500
    }

    /** Plays four short songs until the player has read into the third one. */
    private fun loadedAhead() = songs(4).also { songs ->
        stage.play(songs)
        stage.until("the third is read") { tidal.read.any { it.startsWith(songs[2].id) } }
        stage.pass(3_000)
    }

    @Test fun theSongsThatWereLoadedAheadAreHeardWithoutAConnection() {
        begin(20)
        val _ = loadedAhead()
        lose()
        heard(1, "the second is heard")
        heard(2, "the third is heard")
        // Without a connection no song can get another address, so none gives its own up.
        val without = (0..2).filter { stage.player.getMediaItemAt(it).localConfiguration == null }
        assertEquals(emptyList<Int>(), without)
    }

    @Test fun theSongsThatWereLoadedAheadAreHeardOnMobileDataThatGivesNothing() {
        begin(20)
        val _ = loadedAhead()
        tidal.gone = true
        mobile()
        heard(1, "the second is heard")
        heard(2, "the third is heard")
    }

    @Test fun aSongThatIsWholeOnThePhoneIsHeardWithoutAConnection() {
        begin()
        val songs = songs(3)
        stage.play(songs)
        stage.until("the second is read") { tidal.read.any { it.startsWith(songs[1].id) } }
        stage.player.seekTo(1, 0)
        heard(1, "the second is heard")
        stage.until("the third is read") { tidal.read.any { it.startsWith(songs[2].id) } }
        stage.pass(3_000)
        lose()
        stage.player.seekTo(2, 0)
        heard(2, "the third, loaded before the loss, is heard")
        stage.pass(1_000)
        stage.player.seekTo(1, 0)
        heard(1, "the second, heard before the loss, is heard again")
    }

    @Test fun aSongThatThePhoneHoldsInPartIsHeardOnMobileDataThatGivesNothing() {
        begin(180)
        val songs = songs(2)
        stage.play(songs)
        stage.pass(5_000)
        stage.player.seekTo(1, 0)
        heard(1, "the second is heard")
        val address = "https://audio.example.test/HI_RES_LOSSLESS/" + songs[0].id
        assertFalse("In part", stage.app.sources.streamingCache.holds(address))
        tidal.gone = true
        mobile()
        stage.player.seekTo(0, 0)
        heard(0, "the first is heard from the part that the phone holds")
    }

    @Test fun aSongKeepsItsAddressWhenTidalGivesNoNewOne() {
        begin()
        val songs = songs(2)
        stage.play(songs)
        stage.until("the second is read") { tidal.read.any { it.startsWith(songs[1].id) } }
        tidal.silent = true
        stage.app.settings.update { it.copy(quality = AudioQuality.HIGH) }
        stage.pass(500)
        stage.player.seekTo(1, 0)
        heard(1, "the second is heard with the address that it had")
    }

    @Test fun songsThatThePhoneHoldsCostNoDataOnMobileData() {
        begin(20)
        val songs = loadedAhead()
        mobile()
        heard(1, "the second is heard")
        heard(2, "the third is heard")
        val second = songs[1].id
        val third = songs[2].id
        assertEquals(listOf("$second HI_RES_LOSSLESS"), tidal.asked.filter { second in it })
        assertEquals(listOf("$third HI_RES_LOSSLESS"), tidal.asked.filter { third in it })
        // Back on Wi-Fi they have the quality of Wi-Fi as they are.
        wifi()
        stage.player.seekTo(1, 0)
        heard(1, "the second is heard again")
        assertEquals(listOf("$second HI_RES_LOSSLESS"), tidal.asked.filter { second in it })
    }

    @Test fun aSongThatThePhoneHoldsIsNotAskedForAgainBackOnWifi() {
        begin(20)
        val songs = loadedAhead()
        heard(2, "the third is heard")
        mobile()
        wifi()
        stage.player.seekTo(0, 0)
        heard(0, "the first is heard again")
        val first = songs[0].id
        assertEquals(listOf("$first HI_RES_LOSSLESS"), tidal.asked.filter { first in it })
    }

    @Test fun aSongThatThePhoneHoldsIsHeardInOfflineModeAfterAChange() {
        begin(20)
        val _ = loadedAhead()
        heard(2, "the third is heard")
        mobile()
        stage.app.settings.update { it.copy(offline = true) }
        stage.pass(500)
        stage.player.seekTo(0, 0)
        heard(0, "the first is heard from the phone")
    }

    /** A queue of thousands of songs is not read again at each report about the network. */
    @Test fun theMarksOfTheOldQualityGoWithTheAddresses() {
        begin(20)
        val songs = loadedAhead()
        heard(2, "the third is heard")
        mobile()
        val others = stage.app.sources.askedOtherThan(AudioQuality.LOW) - songs[2].id
        assertEquals(emptySet<String>(), others)
    }

    @Test fun aSongThatBecameAFileKeepsNoMarkOfItsQuality() = runBlocking {
        begin()
        val song = songs(1).single()
        val sources = stage.app.sources
        val _ = sources.resolve(song)
        assertEquals(setOf(song.id), sources.askedOtherThan(AudioQuality.LOW))
        val file = Songs(folder.newFolder(), count = 1, seconds = 1).file("song-0")
        stage.app.library.save(song.copy(localUri = Uri.fromFile(file).toString()))
        val _ = sources.resolve(song)
        assertTrue(sources.askedOtherThan(AudioQuality.LOW).isEmpty())
    }
}
