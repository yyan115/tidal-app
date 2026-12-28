package io.github.yyan115.opentune

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.playback.WidgetState
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The app can end at any moment of a sign-out: Android stops it, or the battery is empty. The
 * account is then either still there with everything, or it is gone with everything as soon as the
 * app has started again.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SignOutCutOffTest {
    private var app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val base: Context = app.baseContext
    private val tidal = TwoListeners()
    private val main = shadowOf(Looper.getMainLooper())

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        app.replaceTidal(tidal.client)
    }

    @After fun close() = app.replaceTidal(null)

    private fun preferences(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)

    private val file = Track("local:230810", "File", "Artist", localUri = "file:///f.flac")
    private val download = Track("230811", "Download", "Artist", localUri = "file:///d.flac")
    private val other = Track("230812", "Other download", "Artist", localUri = "file:///o.flac")
    private val ofThePhone = listOf(file.id, download.id)

    private fun fill() {
        val songs = (1..3).map { Track("23080$it", "Song $it", "Artist") }
        app.library.setFavorite(songs[0], true)
        app.library.save(file)
        app.library.saveDownload(download, "download")
        app.library.saveDownload(other, "other")
        // TIDAL holds the heart of the download, so the list of the account names it.
        app.library.cache("1", "favorites", JsonCodec.encodeTracks(listOf(download)))
        app.library.cache("1", "albums", "[]")
        val _ = app.downloads.list.add(
            listOf(Download(songs[1]), Download(songs[2], failed = true, error = "gone"))
        )
        preferences("search").edit().putString("recent", "[\"gift for anna\"]").apply()
        // The download plays, at seven seconds.
        val queue = listOf(file, songs[1], download).map(JsonCodec::storeTrack)
        SavedQueueFiles(app).newQueue(
            QueueSnapshot(queue, listOf(false, false, false), 2, 7_000, false, 0)
        ).commit()
        WidgetState.write(app, WidgetState.Snapshot(songs[1].title, "Artist", false))
        app.settings.update { it.copy(scrobble = true) }
        app.library.queueScrobble(1, "{}")
    }

    private fun queued(): List<String> = preferences("playback").getString("queue", null)
        ?.let { JsonCodec.decodeTracks(it).map(Track::id) }.orEmpty()

    /** What there is of the account. */
    private fun left(): Map<String, Boolean> = mapOf(
        "the session" to tidal.client.signedIn,
        "a saved song" to app.library.favorites().any { it.id !in ofThePhone },
        "the albums" to (app.library.cache("1", "albums") != null),
        "the downloads" to app.downloads.list.rows(0, 10).isNotEmpty(),
        "the searches" to preferences("search").contains("recent"),
        "the queue" to queued().any { it !in ofThePhone },
        "the widget" to (WidgetState.read(app) != null)
    )

    /** What belongs to the phone and to the listener, whoever signs out. */
    private fun assertThePhoneKeepsItsOwn(step: Int) {
        assertEquals(
            "After step $step, the queue",
            ofThePhone,
            queued().filter(ofThePhone::contains)
        )
        assertEquals(
            "After step $step, the songs on the phone",
            (ofThePhone + other.id).sorted(),
            app.library.localTracks().map(Track::id).sorted()
        )
        val saved = SavedQueueFiles(app).values()
        val playing = queued()[saved["index"] as Int]
        assertEquals("After step $step, the song that plays", download.id, playing)
        assertEquals("After step $step, its place", 7_000L, saved["position"])
        assertTrue(
            "After step $step, a download that was not saved has no heart",
            app.library.favorites().none { it.id == other.id }
        )
    }

    private fun endAndStartAgain() {
        app = startedAgain(app, base) { it.replaceTidal(tidal.client) }
    }

    /**
     * Lets the sign-out go on for [steps] tasks of the main thread, each once it is there. The
     * library is held while a task runs, so that no work with it can end before the task that
     * asked for it waits, and each piece of that work is a step on every computer.
     */
    private fun run(signOut: Job, steps: Int) = repeat(steps) {
        awaitTask("the next step") { signOut.isCompleted }
        if (!main.isIdle) synchronized(app.library) { main.runOneTask() }
    }

    // Fixes: Data of a TIDAL account left when the app ended during the sign-out
    // Fixes the kind (table): Data of a TIDAL account left when the app ended during the sign-out
    @Test fun aSignOutThatTheEndOfTheAppCutOffIsDoneAtTheNextStart() {
        val gone = left().mapValues { false }
        var step = 0
        var cutOff = 0
        var over = false
        while (!over) {
            onTheSide("the sign-in") { tidal.signIn("1") }
            fill()
            val signOut = app.account.signOut(listOf(download))
            run(signOut, step)
            over = signOut.isCompleted
            endAndStartAgain()
            assertThePhoneKeepsItsOwn(step)
            if (tidal.client.signedIn) {
                assertEquals("After step $step", gone.mapValues { true }, left())
            } else {
                if (!over) cutOff++
                assertEquals("After step $step", gone, left())
                val saved = app.library.favorites().map(Track::id)
                assertTrue("After step $step, the download stays saved", download.id in saved)
            }
            onTheSide("the next sign-in") { tidal.signIn("2") }
            assertThePhoneKeepsItsOwn(step)
            assertEquals("The next one", gone + ("the session" to true), left())
            assertEquals("Scrobbling", false, app.settings.state.value.scrobble)
            assertEquals("Listens", 0, app.library.pendingScrobbles().size)
            step++
        }
        assertTrue("The sign-out was cut off at $cutOff steps", cutOff > 5)
    }

    @Test fun aWidgetThatNamesASongOfThePhoneStaysAfterASignOut() {
        onTheSide("the sign-in") { tidal.signIn("1") }
        app.library.save(file)
        WidgetState.write(app, WidgetState.Snapshot(file.title, file.artist, false))
        val signOut = app.account.signOut(emptyList())
        runUntil("the sign-out") { signOut.isCompleted }
        assertEquals(file.title, WidgetState.read(app)?.title)
    }

    /** A song of TIDAL can have the title of a song of the phone. */
    @Test fun aWidgetThatNamesASongOfTheAccountGoesAlsoWhenThePhoneHasThatTitle() {
        onTheSide("the sign-in") { tidal.signIn("1") }
        app.library.save(file)
        WidgetState.write(app, WidgetState.Snapshot(file.title, "Another artist", false))
        val signOut = app.account.signOut(emptyList())
        runUntil("the sign-out") { signOut.isCompleted }
        assertNull(WidgetState.read(app))
    }

    /** The note of a forgotten listener whom nobody knows names no account. */
    @Test fun aNoteWithoutAnAccountDoesNotEndTheNextSignIn() {
        app.library.cache("shared", "leaving", "")
        onTheSide("the sign-in") { tidal.signIn("1") }
        assertEquals("1", tidal.client.accountId)
    }

    /** The library could not be written at the end of a sign-out, so the note of it is left. */
    @Test fun aNoteThatIsLeftDoesNotEndTheNextSessionOfTheSameListener() {
        onTheSide("the sign-in") { tidal.signIn("1") }
        val signOut = app.account.signOut(emptyList())
        runUntil("the sign-out") { signOut.isCompleted }
        app.library.cache("shared", "leaving", "1")
        onTheSide("the next sign-in") { tidal.signIn("1") }
        endAndStartAgain()
        assertEquals("1", tidal.client.accountId)
    }
}
