package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import io.github.yyan115.opentune.core.RetryBackoff
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A song that waits for its server while another app plays. The player gave the audio focus up with
 * the failure, so it hears nothing of the other app, and only the listener starts the music again.
 */
@UnstableApi
class AnotherAppPlaysTest : PlayerBase() {
    private lateinit var sound: ByteArray
    private val file get() = h.songs.file(song(0).id)

    private val allTries = RetryBackoff.DEFAULT_WAITS.sum() + 5_000

    /** Sets a queue whose first song fails as a lost connection does, and waits for its try. */
    private fun waitForTheServer() {
        sound = file.readBytes()
        h.onDevice = false
        file.writeBytes(ByteArray(4_096) { (it * 31).toByte() })
        h.setQueue(listOf(song(0), song(2)))
        h.player.play()
        repeat(100) {
            h.settle()
            if (h.recoveries.lastOrNull() == "retry in 2 s" && h.waits) return
            h.tick()
        }
        error("No wait for the server: ${h.recoveries}")
    }

    private fun serverAnswersAgain() = file.writeBytes(sound)

    private fun assertStaysSilent(what: String) {
        h.idle(allTries)
        h.settle()
        assertFalse("$what: ${h.recoveries}", h.player.playWhenReady)
        assertFalse("$what: ${h.recoveries}", h.player.isPlaying)
    }

    @Test fun aSongThatWaitsForItsServerStaysPausedWhenAnotherAppPlays() {
        waitForTheServer()
        serverAnswersAgain()
        h.othersPlay = true
        h.recovery.otherSoundChanged()
        // The other app ends, and the network returns.
        h.othersPlay = false
        h.recovery.otherSoundChanged()
        h.recovery.connected()
        assertStaysSilent("after the other app")
        // The button of play.
        Util.handlePlayButtonAction(h.player)
        h.settle()
        assertTrue(h.recoveries.toString(), h.player.isPlaying)
    }

    /** What happens while the song waits, which starts it when no other app plays. */
    private val starts = listOf<Pair<String, () -> Unit>>(
        "the next try is due" to { serverAnswersAgain() },
        "the network returns during a wait" to {
            serverAnswersAgain()
            h.recovery.connected()
        },
        "the network returns after the last try" to {
            h.othersPlay = false
            h.idle(allTries)
            serverAnswersAgain()
            h.othersPlay = true
            h.recovery.connected()
        },
        "another app begins and ends after the last try" to {
            h.othersPlay = false
            h.idle(allTries)
            h.othersPlay = true
            h.recovery.otherSoundChanged()
            h.othersPlay = false
            serverAnswersAgain()
            h.recovery.connected()
        }
    )

    // Fixes the kind (table): Music starting over another app after a lost connection
    @Test fun nothingButTheListenerStartsASongWhileAnotherAppPlays() {
        for ((what, start) in starts) {
            h.kill()
            h.build()
            h.othersPlay = false
            waitForTheServer()
            h.othersPlay = true
            start()
            assertStaysSilent(what)
            serverAnswersAgain()
        }
    }

    @Test fun aFailureOfThePhoneIsTriedAgainWhileAnotherAppPlays() {
        var asked = 0
        h.opens = { asked++ >= 2 }
        h.othersPlay = true
        h.setQueue(listOf(song(0), song(2)))
        h.player.play()
        h.idle(5_000)
        h.settle()
        assertTrue(h.recoveries.toString(), h.player.isPlaying)
    }
}
