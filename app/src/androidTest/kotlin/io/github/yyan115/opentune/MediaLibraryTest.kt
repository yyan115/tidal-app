package io.github.yyan115.opentune

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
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

private const val VOLUME_LIMIT_S = 20L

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
        val _ = onMain { browser.getLibraryRoot(null) }.ok()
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

    /** The controls that Android gives to a car, a watch or a Bluetooth device. */
    private fun platformControls() = read {
        android.media.session.MediaController(
            context,
            PlaybackService.openSession!!.platformToken
        )
    }

    /** What the player of the service holds: its speed, its volume and the use of its sound. */
    private fun sound() = read {
        PlaybackService.openSession!!.player.let {
            Triple(it.playbackParameters.speed, it.volume, it.audioAttributes.usage)
        }
    }

    private fun waitFor(what: String, ready: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!read(ready)) {
            assertTrue(what, System.currentTimeMillis() < deadline)
            Thread.sleep(50)
        }
    }

    /**
     * Another app asks for a speed, a volume and other audio attributes, with bit-perfect output
     * off, on, and off again.
     */
    // Fixes: Playback speed or player volume changed by another app
    @Test fun noOtherAppChangesTheSoundOfThePlayer() {
        val item = onMain { browser.getChildren("recent", 0, 50, null) }.ok().first {
            songOf(it) == track.id
        }
        instrumentation.runOnMainSync {
            // Nobody asks the song to play. It stands still, so that the position says which
            // commands have arrived.
            browser.setMediaItem(item)
            browser.prepare()
        }
        waitFor("The song is ready") { browser.playbackState == Player.STATE_READY }
        val controls = platformControls()
        try {
            listOf(false, true, false).forEachIndexed { round, bitPerfect ->
                instrumentation.runOnMainSync {
                    app.settings.update { it.copy(bitPerfect = bitPerfect) }
                    controls.transportControls.setPlaybackSpeed(1.5f)
                    browser.setPlaybackSpeed(1.5f)
                    browser.volume = 0.5f
                    browser.setAudioAttributes(
                        AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build(),
                        false
                    )
                }
                // Android and the service take commands in their order, so the player is at the new
                // position after they took the ones before.
                val position = 5_000L + round * 1_000
                controls.transportControls.seekTo(position)
                waitFor("The last command arrived") { browser.currentPosition == position }
                val _ = onMain { browser.getLibraryRoot(null) }.ok()
                assertEquals(
                    "Speed, volume and use of the sound with bit-perfect output $bitPerfect",
                    Triple(1f, 1f, C.USAGE_MEDIA),
                    sound()
                )
                assertEquals(
                    "Android offers the speed to other apps with bit-perfect output $bitPerfect",
                    0L,
                    (controls.playbackState?.actions ?: 0) and
                        android.media.session.PlaybackState.ACTION_SET_PLAYBACK_SPEED
                )
            }
        } finally {
            instrumentation.runOnMainSync {
                app.settings.update { it.copy(bitPerfect = false) }
            }
        }
    }

    /**
     * A watch and the media controls of Android change the volume of the phone in this way.
     * Android 10 to 15 tell of a change after they stored it, from one message that the next change
     * writes into as well. So the volume is put back only once Android told of the change, or two
     * threads write into that message at once, which ends the system process.
     */
    @Test fun theVolumeKeysOfAControllerChangeTheVolumeOfThePhone() {
        val audio = context.getSystemService(AudioManager::class.java)
        val before = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val told = CountDownLatch(1)
        val listener = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
                val volume = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
                if (stream == AudioManager.STREAM_MUSIC && volume == 6) told.countDown()
            }
        }
        ContextCompat.registerReceiver(
            context,
            listener,
            IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
            platformControls().adjustVolume(AudioManager.ADJUST_RAISE, 0)
            assertTrue(
                "The volume of the phone rises by one step",
                told.await(VOLUME_LIMIT_S, TimeUnit.SECONDS)
            )
            assertEquals(6, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        } finally {
            context.unregisterReceiver(listener)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, before, 0)
        }
    }

    @Test fun unknownFoldersAreEmpty() {
        assertTrue(
            onMain { browser.getChildren("album:does-not-exist", 0, 10, null) }.ok().isEmpty()
        )
    }
}
