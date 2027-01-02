package io.github.yyan115.opentune

import android.os.Build
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a listener does with the app, on the app that is released: made small by R8, without the
 * parts for the tests, and unchanged apart from the key that signs it. A class that R8 takes out
 * or renames although something asks for it by its name fails here and in no other test, because
 * they all run on the debug app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ReleaseAppTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -1)
    val release = ReleaseApp()

    private val app get() = release.app
    private val ears get() = release.ears
    private val tidal get() = release.tidal

    @Before fun listen() = ears.open()

    /** Lets the app show notifications, which it asks for with the first download. */
    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            app.shell("pm grant ${app.name} android.permission.POST_NOTIFICATIONS")
        }
    }

    private fun connection(there: Boolean) {
        val to = if (there) "enable" else "disable"
        app.shell("svc wifi $to")
        app.shell("svc data $to")
        release.network.away = !there
        if (there) {
            val _ = AppNetwork().await()
        }
    }

    /** Puts the song whose menu is open into a new playlist, at [home]. */
    private fun putIntoANewPlaylist(name: String, home: String) {
        listOf("Add to playlist", "New playlist", "Name").forEach { app.press(it) }
        app.type(name)
        app.press(home)
        app.press("Create")
    }

    /** Opens the menu of a song in the list that is on the screen. */
    private fun optionsOf(song: String) {
        app.scrollTo("Options for $song")
        app.press("Options for $song")
    }

    @Test fun theFirstStartLeadsThroughTheSignInToHome() {
        app.open()
        app.press("Sign in to TIDAL")
        if (Build.VERSION.SDK_INT >= 33) {
            app.press("Allow")
            val _ = app.waitFor(Regex("Allow .* to send you notifications[?]"))
            app.press("Allow")
            val _ = app.waitFor("Allowed")
        }
        app.press("Continue")
        val _ = app.waitFor("The Hits")
        app.waitUntil("The app asks for the covers") { release.network.covers.get() > 0 }
        app.tab("Library")
        val _ = app.waitFor("2 tracks")
        val _ = app.waitFor("Song 2")
    }

    @Test fun aSongOfAnAlbumThatWasFoundPlaysWithItsSound() {
        release.signIn()
        app.tab("Search")
        app.press("Tracks, albums, artists")
        app.type("Album")
        app.press("Albums")
        app.press("Album ${ToneSongs.ALBUM}")
        app.press("Song 2")
        ears.waitForSong(2, 0..2)
        app.tab("Song 2")
        app.touchTheSeekBar(0.75f)
        ears.waitForSong(2, 8..11)
        app.press("Next track")
        ears.waitForSong(3, 0..2)
        app.press("Pause")
        ears.waitForSilence()
        app.press("Play")
        ears.waitForSong(3)
        app.press("Shuffle")
        app.press("Next track")
        app.waitUntil("Another song after the shuffled one") {
            ears.heard(1).any { it.song != 0 && it.song != ToneSongs.tone(3) }
        }
    }

    @Test fun aSongIsSavedAndPutIntoAPlaylist() {
        release.signIn()
        release.openTheAlbum()
        optionsOf("Song 4")
        app.press("Save track")
        app.waitUntil("TIDAL has the saved song") { 4 in tidal.tracks }
        optionsOf("Song 4")
        putIntoANewPlaylist("Evening drive", "TIDAL")
        app.waitUntil("TIDAL has the playlist with the song") {
            tidal.playlistItems.values.any { it.toList() == listOf(4) }
        }
        app.tab("Library")
        val _ = app.waitFor("Song 4")
    }

    @Test fun aDownloadedSongPlaysWithoutANetwork() {
        allowNotifications()
        release.signIn()
        release.openTheAlbum()
        optionsOf("Song 3")
        app.press("Download")
        val _ = app.waitFor("Available offline", 60)
        app.shell("am force-stop ${app.name}")
        try {
            connection(there = false)
            app.open()
            app.tab("On device")
            app.press("Song 3")
            ears.waitForSong(3)
        } finally {
            connection(there = true)
        }
    }

    @Test fun aMusicVideoPlaysOnInItsSmallWindow() {
        release.signIn()
        release.openLink("video/${ToneSongs.VIDEO}")
        ears.waitForTone(ToneSongs.VIDEO_TONE)
        val large = waitForThePicture()
        // The buttons of a video go after a while, and a touch on the picture brings them back.
        app.waitUntil("The buttons go") { app.find("Picture in picture") == null }
        app.press(Regex("Video ${ToneSongs.VIDEO} .*"))
        app.press("Picture in picture")
        app.waitUntil("The small window") {
            "ode=pinned" in app.shell("dumpsys activity activities")
        }
        ears.waitForTone(ToneSongs.VIDEO_TONE)
        app.waitUntil("The picture in the small window") { yellow() in 1 until large }
    }

    /** The points of the yellow box that runs through the video on a blue ground. */
    private fun yellow() = app.points { red, green, blue -> red > 200 && green > 170 && blue < 90 }

    private fun waitForThePicture(): Int {
        var points = 0
        app.waitUntil("The picture of the video") {
            points = yellow()
            points > 0
        }
        return points
    }

    @Test fun theWidgetAndTheButtonsOfAHeadsetReachThePlayer() {
        release.signIn()
        release.openTheAlbum()
        app.press("Song 2")
        ears.waitForSong(2)
        // A home screen with a new widget, because Android takes the old ones away with the app.
        app.shell(
            "am start -W --activity-clear-task -n ${Ears.STAND_IN}/.HomeScreen " +
                "--es app ${app.name}"
        )
        val _ = app.waitFor("Song 2")
        var button = emptyList<Float>()
        app.waitUntil("The button of the widget") {
            button = ears.standIn("widget").split(' ').mapNotNull(String::toFloatOrNull)
            button.size == 2
        }
        app.touch(button[0], button[1])
        ears.waitForSilence()
        app.shell("input keyevent KEYCODE_HEADSETHOOK")
        ears.waitForSong(2)
        app.shell("input keyevent KEYCODE_MEDIA_NEXT")
        ears.waitForSong(3)
        app.shell("input keyevent KEYCODE_MEDIA_PLAY_PAUSE")
        ears.waitForSilence()
    }

    @Test fun aBackupBringsThePlaylistOfThePhoneBack() {
        release.signIn()
        app.tab("Library")
        optionsOf("Song 2")
        putIntoANewPlaylist("On this phone", "Local")
        app.press("Settings")
        app.scrollTo("Back up data")
        app.press("Back up data")
        app.press("Download")
        app.press(Regex("(?i)save"))
        val _ = app.waitFor("Backup saved")
        app.clear()
        release.signIn()
        app.press("Settings")
        app.scrollTo("Restore data")
        app.press("Restore data")
        app.press("Download")
        app.press(ReleaseApp.BACKUP)
        val _ = app.waitFor(Regex("Restored .*"))
        app.back()
        app.tab("Library")
        app.press("Playlists")
        app.press("On this phone")
        val _ = app.waitFor("Song 2")
    }

    @Test fun theQueueIsThereAfterTheAppWasEnded() {
        release.signIn()
        release.openTheAlbum()
        app.press("Song 2")
        ears.waitForSong(2, 2..11)
        app.press("Pause")
        ears.waitForSilence()
        app.shell("am force-stop ${app.name}")
        app.open()
        val _ = app.waitFor("Song 2")
        app.press("Play")
        ears.waitForSong(2, 1..11)
    }

    @Test fun afterTheSignOutTheAppIsNotConnectedAnyMore() {
        release.signIn()
        app.press("Settings")
        app.press("Connected to TIDAL")
        app.press("Disconnect")
        val _ = app.waitFor("Connect TIDAL")
        app.shell("am force-stop ${app.name}")
        app.open()
        app.press("Settings")
        val _ = app.waitFor("Connect TIDAL")
        assertNull(app.find("Connected to TIDAL"))
    }

    /** The app that the listeners have now, and then the new one over it. */
    @Test fun anUpdateKeepsTheAccountThePlaylistsAndTheDownloads() {
        app.shell("pm uninstall ${app.name}")
        assertEquals("Success", app.shell("pm install ${ReleaseApp.FOLDER}/previous.apk"))
        allowNotifications()
        release.signIn()
        release.openTheAlbum()
        optionsOf("Song 3")
        app.press("Download")
        optionsOf("Song 5")
        putIntoANewPlaylist("From before", "Local")
        app.waitUntil("The playlist is made") { app.find("Create") == null }
        app.tab("On device")
        val _ = app.waitFor("Song 3", 60)
        app.shell("am force-stop ${app.name}")
        assertEquals("Success", app.shell("pm install -r ${ReleaseApp.FOLDER}/new.apk"))
        val signIns = tidal.log.count { "oauth/token" in it }
        app.open()
        app.tab("Library")
        val _ = app.waitFor("2 tracks")
        app.press("Playlists")
        app.press("From before")
        val _ = app.waitFor("Song 5")
        app.tab("On device")
        app.press("Song 3")
        ears.waitForSong(3)
        assertTrue(tidal.log.count { "oauth/token" in it } <= signIns + 1)
    }
}
