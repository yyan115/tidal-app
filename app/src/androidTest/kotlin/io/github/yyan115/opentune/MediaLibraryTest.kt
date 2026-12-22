package io.github.yyan115.opentune

import android.content.ComponentName
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Browses the library the way a car or a Bluetooth device does. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaLibraryTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private lateinit var browser: MediaBrowser
    private lateinit var track: Track
    private var screen: androidx.test.core.app.ActivityScenario<MainActivity>? = null

    private fun <T> onMain(block: () -> ListenableFuture<T>): T {
        lateinit var future: ListenableFuture<T>
        val latch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            future = block()
            future.addListener({ latch.countDown() }, MoreExecutors.directExecutor())
        }
        assertTrue("The media service did not answer", latch.await(20, TimeUnit.SECONDS))
        return future.get()
    }

    private fun <T : Any> androidx.media3.session.LibraryResult<T>.ok(): T {
        assertEquals(
            "library result code (sessionError=${sessionError?.message})",
            androidx.media3.session.SessionResult.RESULT_SUCCESS,
            resultCode
        )
        return value!!
    }

    private fun <T> read(block: () -> T): T {
        var value: T? = null
        instrumentation.runOnMainSync { value = block() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    @Before fun connect() {
        val file = File(app.filesDir, "browse-test.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        track = Track(
            "local:browse-test",
            "Night Walk",
            "Playback test",
            "Local audio checks",
            durationMs = 30_000,
            localUri = Uri.fromFile(file).toString()
        )
        app.library.save(track)
        app.library.played(track)
        // From Android 15 on, Android refuses audio focus to an app that is not on the screen and
        // has no service in the foreground yet, which is what this test is before it plays. The app
        // is on the screen, as it is when the listener has opened it.
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            screen = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        }
        browser = onMain {
            MediaBrowser.Builder(
                context,
                SessionToken(context, ComponentName(context, PlaybackService::class.java))
            ).buildAsync()
        }
    }

    @After fun disconnect() {
        instrumentation.runOnMainSync { browser.release() }
        screen?.close()
    }

    @Test fun rootListsTheFoldersAndRecentTracksArePlayable() {
        val root = onMain { browser.getLibraryRoot(null) }.ok()
        assertEquals(context.getString(R.string.app_name), root.mediaMetadata.title.toString())
        val top = onMain { browser.getChildren(root.mediaId, 0, 50, null) }.ok()
        assertEquals(
            listOf("Recently played", "Tracks", "Albums", "Playlists", "On device"),
            top.map { it.mediaMetadata.title.toString() }
        )
        assertTrue(top.all { it.mediaMetadata.isBrowsable == true })
        val recent = onMain { browser.getChildren("recent", 0, 50, null) }.ok()
        // A song of a list carries the list in its id, so that a car plays the rest of the list
        // after it.
        val item = recent.first { songOf(it) == track.id }
        assertEquals(
            "recent",
            io.github.yyan115.opentune.playback.BrowseTree.entry(item.mediaId)?.first
        )
        assertEquals(true, item.mediaMetadata.isPlayable)
        assertEquals("Night Walk", item.mediaMetadata.title.toString())
        val downloads = onMain { browser.getChildren("downloads", 0, 50, null) }.ok()
        assertTrue(downloads.any { songOf(it) == track.id })
    }

    @Test fun searchFindsDeviceTracks() {
        val results = onMain { browser.getSearchResult("Night Wa", 0, 20, null) }.ok()
        assertTrue(results.any { it.mediaId == track.id })
    }

    @Test fun aTrackChosenInTheBrowserStartsPlaying() {
        val item = onMain { browser.getChildren("recent", 0, 50, null) }.ok().first {
            songOf(it) == track.id
        }
        instrumentation.runOnMainSync {
            browser.setMediaItem(item)
            browser.prepare()
            browser.play()
        }
        val deadline = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < deadline && !read { browser.isPlaying }) {
            Thread.sleep(250)
        }
        assertTrue("Playback did not start", read { browser.isPlaying })
        assertEquals(track.id, read { browser.currentMediaItem?.mediaId })
        instrumentation.runOnMainSync { browser.pause() }
    }

    /**
     * The song of an entry of a list, or the id of an item that is not in a list, such as a search
     * result.
     */
    private fun songOf(item: androidx.media3.common.MediaItem) =
        io.github.yyan115.opentune.playback.BrowseTree.entry(item.mediaId)?.second ?: item.mediaId

    // Fixes: Songs not sent through Bit-perfect USB output in rare cases
    @Test fun noOtherAppTurnsOnAudioOffload() {
        val offload = AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED).build()
        instrumentation.runOnMainSync {
            browser.trackSelectionParameters = browser.trackSelectionParameters.buildUpon()
                .setAudioOffloadPreferences(offload).build()
        }
        // The service takes the calls of a controller in their order, so its answer to this one
        // comes after it took the one before.
        onMain { browser.getLibraryRoot(null) }.ok()
        assertEquals(
            "The offload mode of the player after another app asked for offload",
            AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
            read { PlaybackService.openSession?.player?.trackSelectionParameters }
                ?.audioOffloadPreferences?.audioOffloadMode
        )
        assertFalse(
            "Another app may select the tracks",
            read { browser.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS) }
        )
    }

    @Test fun unknownFoldersAreEmpty() {
        assertTrue(
            onMain { browser.getChildren("album:does-not-exist", 0, 10, null) }.ok().isEmpty()
        )
    }
}
