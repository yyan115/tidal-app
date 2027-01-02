package io.github.yyan115.opentune

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The queue that is saved as a playlist of the phone while the storage runs full. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class WholeQueueOnAPhoneTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val screens = ViewModelStore()
    private val files = mutableListOf<File>()
    private lateinit var model: MainViewModel
    private var offline = false

    @Before fun open() {
        offline = app.settings.state.value.offline
        app.settings.update { it.copy(offline = true) }
        instrumentation.runOnMainSync {
            val factory = ViewModelProvider.AndroidViewModelFactory(app)
            model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        }
        awaitThePlayer(model)
    }

    @After fun close() {
        instrumentation.runOnMainSync {
            model.stopPlayback()
            screens.clear()
        }
        app.settings.update { it.copy(offline = offline) }
        app.library.writableDatabase.execSQL("DROP TRIGGER IF EXISTS full")
        files.forEach { val _ = it.delete() }
    }

    private fun song(number: Int): Track {
        val file = File(app.cacheDir, "whole-$number.wav").apply { writeBytes(ByteArray(64)) }
        files += file
        val address = Uri.fromFile(file).toString()
        return Track("local:whole-$number", "Queued $number", "Me", localUri = address)
            .also(app.library::save)
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + LIMIT
        while (!done()) {
            assertTrue(what, SystemClock.elapsedRealtime() < end)
            Thread.sleep(50)
        }
    }

    private fun names() = app.library.playlists().filter { it.title == "Whole queue" }
        .map { it.trackIds.size }

    // Fixes: Playlist left with a part of its songs when the storage is full
    @Test fun theQueueIsSavedWithAllItsSongsOrNotAtAll() {
        val songs = (1..SONGS).map(::song)
        // The screens connect to the player in their own time, and a press before that is lost.
        var pressed = 0L
        until("No queue") {
            val isThere = model.state.value.playback.queue.size == SONGS
            if (!isThere && SystemClock.elapsedRealtime() - pressed >= PRESS_EVERY) {
                pressed = SystemClock.elapsedRealtime()
                instrumentation.runOnMainSync { model.play(songs) }
            }
            isThere
        }
        app.library.writableDatabase.execSQL(
            "CREATE TRIGGER full BEFORE INSERT ON playlist_tracks WHEN NEW.position>=1 " +
                "BEGIN SELECT RAISE(ABORT,'database or disk is full'); END"
        )
        instrumentation.runOnMainSync {
            model.messageShown()
            val _ = model.saveQueueAsPlaylist("Whole queue")
        }
        val refused = app.getString(R.string.notify_playlist_not_saved)
        until("No message") { model.state.value.message == refused }
        assertEquals(emptyList<Int>(), names())
        app.library.writableDatabase.execSQL("DROP TRIGGER full")
        instrumentation.runOnMainSync {
            val _ = model.saveQueueAsPlaylist("Whole queue")
        }
        until("No playlist") { names() == listOf(SONGS) }
    }

    private companion object {
        const val SONGS = 3
        const val PRESS_EVERY = 500L
        const val LIMIT = 20_000L
    }
}
