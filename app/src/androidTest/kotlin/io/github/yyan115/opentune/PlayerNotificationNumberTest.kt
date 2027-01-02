package io.github.yyan115.opentune

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android tells notifications apart by their number. The media controls of Android 13 and 14 can
 * handle the removal of a player notification seconds late, and a new one with the same number was
 * then dismissed in its place, which stopped the new song.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerNotificationNumberTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private lateinit var player: MediaController
    private lateinit var screen: ActivityScenario<MainActivity>
    private lateinit var songs: List<MediaItem>

    @Before fun connect() {
        // Android 15 lets an app start to play only while its screen is open.
        app.settings.update { it.copy(welcomeDone = true, setupPending = false) }
        screen = ActivityScenario.launch(MainActivity::class.java)
        val file = File(app.filesDir, "notification-number.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        songs = (1..2).map { number ->
            val song = Track(
                "local:notification-number-$number",
                "Number Walk $number",
                "Player test",
                localUri = Uri.fromFile(file).toString(),
                durationMs = 30_000
            )
            app.library.save(song)
            MediaItem.Builder().setMediaId(song.id).build()
        }
        player = MediaController.Builder(
            app,
            SessionToken(app, ComponentName(app, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
    }

    @After fun release() {
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
            player.release()
        }
        screen.close()
    }

    private fun await(what: String, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (true) {
            var now = false
            instrumentation.runOnMainSync { now = ready() }
            if (now) return
            check(System.currentTimeMillis() < end) { "No sign of $what after 20 s" }
            Thread.sleep(50)
        }
    }

    private fun play(song: MediaItem) {
        instrumentation.runOnMainSync {
            player.setMediaItem(song)
            player.prepare()
            player.play()
        }
        await("the song to play") { player.isPlaying }
        await("the notification of the player") { notifications().isNotEmpty() }
    }

    private fun notifications(): List<StatusBarNotification> =
        app.getSystemService(NotificationManager::class.java).activeNotifications.filter {
            it.notification.category == "transport"
        }

    /** Android takes a notification up and removes one a moment after the app asked for it. */
    private fun oneNotificationOf(title: String) = notifications().singleOrNull()?.notification
        ?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title

    /**
     * Waits for the one notification of [title]. Android drops an update of an app that just made
     * more than five in a second, and the updates of the tests before this one count as well. The
     * next event of the player shows the song then, so a late one is asked for with its button.
     */
    private fun awaitNotificationOf(title: String) {
        var asked = SystemClock.uptimeMillis()
        await("the notification of $title") {
            val now = SystemClock.uptimeMillis()
            val there = oneNotificationOf(title)
            if (!there && now - asked > 2_000) {
                asked = now
                player.playWhenReady = !player.playWhenReady
            }
            there
        }
    }

    /**
     * Waits for the one notification of [title] and looks for a second more, so that a second
     * notification that comes late is seen. A slow phone cannot make the second look fail.
     */
    private fun oneNotificationStays(title: String) {
        await("one notification, of $title") { oneNotificationOf(title) }
        val end = SystemClock.uptimeMillis() + 1_000
        while (SystemClock.uptimeMillis() < end && oneNotificationOf(title)) Thread.sleep(50)
        assertTrue("A second notification of $title or another one came", oneNotificationOf(title))
    }

    // Fixes: Playback stopping by itself just after it starts on Android 13 and 14
    @Test fun theNotificationAfterAnEmptyPlayerIsANewOneForAndroid() {
        play(songs[0])
        val first = notifications().single().key
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
        }
        await("the removal of the notification") { notifications().isEmpty() }
        play(songs[1])
        assertNotEquals(
            "Android would take the new notification for the removed one",
            first,
            notifications().single().key
        )
    }

    @Test fun theNextSongOfAQueueKeepsTheNotification() {
        play(songs[0])
        val first = notifications().single().key
        play(songs[1])
        awaitNotificationOf("Number Walk 2")
        assertEquals(first, notifications().single().key)
    }

    @Test fun aQueueThatIsReplacedInOneStepLeavesOneNotification() {
        play(songs[0])
        instrumentation.runOnMainSync {
            player.clearMediaItems()
            player.setMediaItem(songs[1])
            player.prepare()
            player.play()
        }
        await("the second song") {
            player.isPlaying && player.currentMediaItem?.mediaId == songs[1].mediaId
        }
        oneNotificationStays("Number Walk 2")
        // A paused player has no hold on its notification, and the one before it goes all the same.
        instrumentation.runOnMainSync {
            player.pause()
            player.clearMediaItems()
            player.setMediaItem(songs[0])
            player.prepare()
        }
        await("the first song, paused") {
            player.playbackState == Player.STATE_READY &&
                player.currentMediaItem?.mediaId == songs[0].mediaId
        }
        oneNotificationStays("Number Walk 1")
    }

    @Test fun aDismissedNotificationEndsThePausedSong() {
        play(songs[0])
        instrumentation.runOnMainSync { player.pause() }
        await("the pause") { !player.playWhenReady }
        notifications().single().notification.deleteIntent.send()
        await("the end of the song") { player.playbackState == Player.STATE_IDLE }
    }
}
