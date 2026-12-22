package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sound of a song or a music video has one way to the device, which goes through the decision
 * about bit-perfect output. A new output, a new player or a setting of the player library that
 * hands the sound to the phone in another way would go around it. So each of them has its one place
 * in the code, and BitPerfectWaysAroundTest runs what stands there.
 */
class OutputWayRulesTest {
    private val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
        .associate { it.name to it.readText() }

    private fun places(call: String) = sources.filterValues { call in it }.keys.sorted()

    @Test fun theSourcesAreFound() {
        assertTrue("Found ${sources.size} files", sources.size > 60)
    }

    @Test fun nothingTurnsOnOffloadOrTunneling() {
        // The selection of the tracks holds both settings.
        val settings = listOf(
            "AudioOffloadPreferences",
            "setTunnelingEnabled(",
            "trackSelectionParameters",
            "setTrackSelectionParameters(",
            "TrackSelector",
            "OFFLOAD_MODE_ENABLED"
        )
        assertEquals(
            "Places that select tracks or turn on offload or tunneling",
            emptyMap<String, List<String>>(),
            settings.associateWith(::places).filterValues { it.isNotEmpty() }
        )
        // The output passes on what the renderer tells it.
        assertEquals(listOf("OutputSink.kt"), places("setOffloadMode("))
        assertEquals(listOf("OutputSink.kt"), places("enableTunnelingV21("))
    }

    // Fixes: Music videos not sent through Bit-perfect USB output
    // Fixes the kind (rule): Music videos not sent through Bit-perfect USB output
    @Test fun everyOutputIsMadeInOnePlace() {
        for (call in listOf(
            "DefaultAudioSink.Builder(",
            "AudioTrackAudioOutputProvider.Builder("
        )) {
            assertEquals(call, listOf("PlayerFactory.kt"), places(call))
        }
        for (call in listOf("AudioTrack.Builder(", "AudioTrack(", "MediaPlayer(", "SoundPool")) {
            assertEquals(call, emptyList<String>(), places(call))
        }
        for (call in listOf("ExoPlayer.Builder(", "DefaultRenderersFactory(")) {
            assertEquals(call, listOf("PlayerFactory.kt"), places(call))
        }
    }

    /**
     * A command that changes the sound of the player is taken away from every controller in one
     * place. The app sends none of them itself, so the speed is always the one of the song.
     */
    // Fixes: Playback speed or player volume changed by another app
    @Test fun nothingChangesTheSpeedOfThePlayerAndNoControllerItsSound() {
        assertEquals(emptyList<String>(), places("setPlaybackSpeed("))
        // The output passes on what the renderer tells it.
        assertEquals(listOf("OutputSink.kt"), places("setPlaybackParameters("))
        assertEquals(listOf("OutputSink.kt"), places("setSkipSilenceEnabled("))
        val service = listOf("PlaybackService.kt")
        assertEquals(service, places("ConnectionResult.DEFAULT_PLAYER_COMMANDS"))
        assertEquals(service, places("ConnectionResult.AcceptedResultBuilder("))
        assertEquals(service, places("setAvailablePlayerCommands("))
        assertEquals(service, places("setAvailablePlayerCommands(PlaybackCommands.ofThePlayer)"))
    }

    /**
     * A player that does not ask these two questions sends a reduced song to a bit-perfect
     * connection, or goes on through the mixer after another player took its connection.
     */
    @Test fun everyPlayerAsksItsOutputsAboutAReducedSongAndALostConnection() {
        val players = places("OpenTuneRenderers(") - "PlayerFactory.kt"
        assertEquals(listOf("PlaybackService.kt", "VideoPlayback.kt"), players)
        for (question in listOf("refuse = outputs::refusal", "stands = outputs::stands")) {
            assertEquals(question, players, places(question))
        }
    }
}
