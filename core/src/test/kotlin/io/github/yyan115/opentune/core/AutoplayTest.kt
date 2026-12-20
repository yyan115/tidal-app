package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayTest {
    private val log = mutableListOf<String>()
    private val asked = mutableListOf<String>()
    private var rules = AutoplayRules(on = true, signedIn = true, offline = false, aiAllowed = true)
    private var radio = listOf(song("2"), song("3"), song("4"))
    private var failure: Exception? = null
    private var played = emptySet<String>()

    private fun song(id: String, ai: Boolean = false) = Track(id, "Song $id", "Artist", ai = ai)

    private val autoplay = Autoplay(
        rules = { rules },
        similarTo = {
            asked += it
            failure?.let { error -> throw error }
            radio
        },
        fresh = { tracks, source ->
            assertEquals("autoplay", source)
            tracks.filterNot { it.id in played }
        },
        log = log::add
    )

    private fun after(last: Track, queued: Set<String> = setOf(last.id)) =
        runBlocking { autoplay.after(last, queued) }.map(Track::id)

    private fun staysBecause(reason: String, last: Track = song("1")) {
        assertEquals(emptyList<String>(), after(last))
        assertEquals(emptyList<String>(), asked)
        assertEquals(listOf("autoplay skipped: $reason"), log)
    }

    // Fixes: Autoplay and the saved queue not working when playback starts from a headset, a car or the widget
    @Test fun aQueueThatEndedGoesOnWithTheRadioOfItsLastSong() {
        assertEquals(listOf("2", "3", "4"), after(song("1")))
        assertEquals(listOf("1"), asked)
    }

    @Test fun theSongsOfTheQueueAreNotAskedForAgain() {
        assertEquals(listOf("3"), after(song("4"), setOf("0", "2", "4")))
        assertEquals(emptyList<String>(), after(song("1"), setOf("1", "2", "3", "4")))
    }

    @Test fun theAvoidRepeatsRuleChoosesFromTheSongsThatAreLeft() {
        played = setOf("3")
        assertEquals(listOf("2", "4"), after(song("1")))
    }

    @Test fun nothingIsAskedForWhileAutoplayIsOff() {
        rules = rules.copy(on = false)
        staysBecause("autoplay is off")
    }

    @Test fun nothingIsAskedForWithoutAnAccount() {
        rules = rules.copy(signedIn = false)
        staysBecause("no TIDAL account")
    }

    @Test fun nothingIsAskedForInOfflineMode() {
        rules = rules.copy(offline = true)
        staysBecause("offline mode is on")
    }

    @Test fun nothingIsAskedForAfterALocalFile() = staysBecause(
        "the last song is a local file",
        song("local:file")
    )

    @Test fun theReasonThatComesFirstIsTheOneThatIsWritten() {
        rules = AutoplayRules(on = false, signedIn = false, offline = true, aiAllowed = true)
        staysBecause("autoplay is off", song("local:file"))
    }

    @Test fun aSongMarkedAsAiPlaysOnlyWhileAiContentIsAllowed() {
        radio = listOf(song("2", ai = true), song("3"))
        rules = rules.copy(aiAllowed = false)
        assertEquals(listOf("3"), after(song("1")))
        rules = rules.copy(aiAllowed = true)
        assertEquals(listOf("2", "3"), after(song("1")))
    }

    @Test fun aRequestThatFailsIsLeftToTheCaller() {
        failure = java.io.IOException("refused")
        assertTrue(runCatching { after(song("1")) }.exceptionOrNull() is java.io.IOException)
    }
}
