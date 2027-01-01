package io.github.yyan115.opentune

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.RefreshPace
import io.github.yyan115.opentune.ui.MainViewModel
import java.time.Duration
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

/**
 * The lists of the library rest after a reading that took long. A change that the listener made
 * does not wait for that rest.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OwnChangeShowsAtOnceTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val screens = ViewModelStore()
    private val song = Track("local:1", "Song", "Artist", localUri = "file:///song.flac")
    private lateinit var model: MainViewModel
    private lateinit var playlist: LocalPlaylist

    @Before fun open() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        playlist = app.library.createPlaylist("Evening")
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        shows("the first lists") { model.state.value.localPlaylists.isNotEmpty() }
    }

    @After fun close() = screens.clear()

    /**
     * Runs the app until [seen] is true. Its clock moves by two seconds at most, which is less than
     * the rest of the lists.
     */
    private fun shows(what: String, seen: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + 10_000
        var passed = 0
        while (!seen()) {
            check(System.currentTimeMillis() < end) { "Not shown: $what" }
            if (passed < 2_000) {
                main.idleFor(Duration.ofMillis(10))
                passed += 10
            } else {
                main.idle()
            }
            Thread.sleep(2)
        }
    }

    /**
     * Waits until the model has stored [change], without a step of the clock. A disk can take some
     * time of its own, which is no part of the rest of the lists.
     */
    private fun stored(change: Job) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + 30_000
        while (!change.isCompleted) {
            check(System.currentTimeMillis() < end) { "The change did not end" }
            main.idle()
            Thread.sleep(2)
        }
    }

    /**
     * Runs the app until a reading that has begun is over, without a step of the clock. A reading
     * goes to a thread beside this one and back more than once. On a busy machine it still runs
     * when what it reads is already shown.
     */
    private fun finishTheReading() {
        repeat(STEPS_OF_A_READING) {
            check(AppThreads.awaitFree()) { "The reading did not end" }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Lets the lists come to a calm: each reading that has begun ends, and its rest passes. How
     * long they rest follows from the time that the machine took for the reading, so the clock
     * passes the longest rest. A reading can begin when a rest ends, so this is done more than
     * once.
     */
    private fun calm() {
        repeat(ROUNDS_TO_A_CALM) {
            finishTheReading()
            shadowOf(Looper.getMainLooper()).idleFor(PAST_THE_LONGEST_REST)
        }
        finishTheReading()
    }

    /** A reading of [read] that takes two seconds, after which the lists rest. */
    private fun aLongReading(what: String = "the song", read: Track = song) {
        val main = shadowOf(Looper.getMainLooper())
        calm()
        app.library.save(read)
        // The changes are gathered, and then the reading begins and waits for this thread.
        main.idleFor(Duration.ofMillis(300))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        shows(what) { model.state.value.local.any { it.title == read.title } }
        // What comes next meets the rest of this reading and not the end of the reading.
        finishTheReading()
    }

    private fun songs() =
        model.state.value.localPlaylists.firstOrNull { it.id == playlist.id }?.trackIds.orEmpty()

    // Fixes: Changes to a playlist or to the files of the phone shown seconds late
    @Test fun aSongAddedToAPlaylistShowsWhileTheListsRest() {
        aLongReading()
        stored(model.addToPlaylist(playlist, song))
        shows("the song in the playlist") { songs() == listOf(song.id) }
    }

    // Fixes the kind (table): Changes to a playlist or to the files of the phone shown seconds late
    @Test fun eachChangeOfTheListenerShowsWhileTheListsRest() {
        val release = Release(playlist.id, "Evening", "", type = ReleaseType.PLAYLIST)
        val changes = listOf<Triple<String, () -> Job, () -> Boolean>>(
            Triple(
                "a new playlist",
                { model.createPlaylist("Morning") },
                { model.state.value.localPlaylists.any { it.title == "Morning" } }
            ),
            Triple(
                "a song added from a page",
                { model.addToPlaylist(release, song, quiet = true) },
                { songs() == listOf(song.id) }
            ),
            Triple(
                "a song taken out",
                { model.removeFromPlaylist(release, song, 0) },
                { songs().isEmpty() }
            ),
            Triple(
                "a new name",
                { model.renamePlaylist(release, "Night") },
                { model.state.value.localPlaylists.any { it.title == "Night" } }
            ),
            Triple(
                "a playlist deleted from its page",
                { model.deletePlaylist(release) },
                { model.state.value.localPlaylists.none { it.id == playlist.id } }
            ),
            Triple(
                "a playlist deleted from the list",
                {
                    val morning = model.state.value.localPlaylists.first { it.title == "Morning" }
                    model.deletePlaylist(morning.id)
                },
                { model.state.value.localPlaylists.none { it.title == "Morning" } }
            ),
            Triple(
                "a file removed",
                { model.removeLocal(song) },
                { model.state.value.local.none { it.id == song.id } }
            )
        )
        aLongReading()
        changes.forEachIndexed { index, (what, change, seen) ->
            // Each change meets lists that rest after a long reading of their own.
            if (index > 0) aLongReading("reading $index", song.copy(title = "Song $index"))
            stored(change())
            shows(what, seen)
        }
    }

    private companion object {
        /** More than the time of the longest rest of the lists and of the gathering before it. */
        val PAST_THE_LONGEST_REST: Duration =
            Duration.ofMillis(RefreshPace.waitAfter(60_000) + RefreshPace.GATHER_MS + 100)

        /** A reading that begins on the way has its rest in the next round. */
        const val ROUNDS_TO_A_CALM = 3

        /** More than the times that one reading goes to another thread and back. */
        const val STEPS_OF_A_READING = 5
    }
}
