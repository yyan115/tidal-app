package io.github.yyan115.opentune

import android.media.MediaCodecList
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.PlaybackRecovery
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every kind of song file on the device: it is heard, or the app says that it cannot be read. What
 * a kind needs of the phone is a decoder, and the phone is asked which ones it has.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SongFilesTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val files = mutableListOf<File>()
    private val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filterNot { it.isEncoder }.flatMap { it.supportedTypes.toList() }.map(String::lowercase)

    @Before fun prepare() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(offline = false, welcomeDone = true, visualizer = false, bitPerfect = false)
            }
        }
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        files.forEach { it.delete() }
    }

    private fun song(kind: SongKind): Track {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        // The player keeps what it has read of an address, so each kind has a name of its own.
        val name = kind.name.filter(Char::isLetterOrDigit)
        val file = File(app.filesDir, "$name.${kind.extension}").also { files += it }
        file.writeBytes(kind.file { name -> assets.open(name).use { it.readBytes() } })
        return Track(
            "local:kind-${files.size}",
            kind.name,
            "Kinds of files",
            "Local audio checks",
            durationMs = SongKinds.MILLIS.toLong(),
            localUri = Uri.fromFile(file).toString(),
            quality = "test"
        ).also(app.library::save)
    }

    private fun play(vararg songs: Track) =
        compose.runOnIdle { model.play(songs.toList(), 0, "", shuffle = false) }

    /** The log says that sound starts once Android plays the output, however short the song is. */
    private fun logged(since: Long, text: String) =
        app.debugLog.entries().any { it.at >= since && it.text.startsWith(text) }

    /**
     * Whether the app tries the song once more after the last failure. Android 13 keeps the memory
     * of an output for up to two seconds after the app gave it back. When eight songs of 96 kHz
     * follow each other faster than that, it refuses the output of the last one. The app says so
     * and plays the song a second later, so that message is not what became of the song.
     */
    private fun triesAgain(since: Long) = app.debugLog.entries()
        .lastOrNull { it.at >= since && it.text.startsWith(Fault.PLAYBACK_ERROR.text) }
        ?.text.orEmpty().contains(", retrying")

    /**
     * Whether the queue ended after the player turned to [song]. The end of the song before can be
     * written late, and its line names no song.
     */
    private fun ended(since: Long, song: Track) = app.debugLog.entries()
        .dropWhile {
            it.at < since || it.song?.id != song.id || !it.text.startsWith("now playing")
        }
        .any { it.text.startsWith("queue ended") }

    /** What became of a song of this kind: heard, the message of the app, or nothing of both. */
    private fun played(kind: SongKind): String {
        if (model.state.value.playback.error != null) {
            // The message of the song before stays until another song plays.
            val since = System.currentTimeMillis()
            play(song(SongKinds.wav[1]))
            compose.waitUntilWhileThePhoneRuns { logged(since, "sound starts") }
            compose.runOnIdle { model.stopPlayback() }
        }
        val begin = System.currentTimeMillis()
        val track = song(kind)
        play(track)
        var result = ""
        compose.waitUntil(15_000) {
            val error = model.state.value.playback.error
            result = when {
                error != null && !triesAgain(begin) -> error
                logged(begin, "sound starts") -> HEARD
                ended(begin, track) -> "over"
                else -> ""
            }
            result.isNotEmpty()
        }
        compose.runOnIdle { model.stopPlayback() }
        return result
    }

    private fun check(kinds: List<SongKind>) {
        val refused = app.getString(R.string.error_file_unreadable)
        val seen = kinds.associate { it.name to played(it) }
        val expected = kinds.associate { kind ->
            kind.name to when {
                !kind.readable -> refused

                kind.codec == null -> HEARD

                kind.codec !in decoders -> refused

                // The decoder of an older Android says that it knows FLAC and leaves out the blocks
                // that name 32 bits.
                "32-bit in every block" in kind.name && seen[kind.name] == refused -> refused

                else -> HEARD
            }
        }
        assertEquals(expected.entries.joinToString("\n"), seen.entries.joinToString("\n"))
    }

    @Test fun everyWavAndFlacFileIsHeardOrTheAppSaysWhyNot() =
        check(SongKinds.wav + SongKinds.flac + SongKinds.others)

    // Fixes: Song file ending at once without a message when it cannot be played
    // Fixes: Some M4A files with uncompressed audio of more than 16 bits not playing
    // Fixes: Noise when playing some M4A files with uncompressed 8-bit audio
    @Test fun everyFileOfQuickTimeIsHeardOrTheAppSaysWhyNot() = check(SongKinds.quickTime)

    @Test fun everyMp4FileIsHeardOrTheAppSaysWhyNot() = check(SongKinds.mp4)

    @Test fun everyMatroskaFileIsHeardOrTheAppSaysWhyNot() = check(SongKinds.matroska)

    // Fixes: Playback stopping at a song file that cannot be read
    @Test fun aFileThatCannotBeReadIsNotTriedAgainAndTheQueueGoesOn() {
        val retries = PlaybackRecovery.retries
        val whole = SongKinds.mp4.first()
        val cutShort = SongKind("M4A, cut short", "m4a") { asset ->
            whole.file(asset).let { it.copyOf(it.size / 2) }
        }
        val refused = SongKinds.all.filterNot { it.readable }.distinctBy { it.extension }
        for (kind in refused + cutShort) {
            val begin = System.currentTimeMillis()
            play(song(kind), song(SongKinds.wav[1]))
            compose.waitUntilWhileThePhoneRuns {
                model.state.value.playback.index == 1 && logged(begin, "sound starts")
            }
            assertNull(kind.name, model.state.value.playback.error)
        }
        assertEquals("Songs that were tried again", retries, PlaybackRecovery.retries)
    }

    private companion object {
        const val HEARD = "heard"
    }
}
