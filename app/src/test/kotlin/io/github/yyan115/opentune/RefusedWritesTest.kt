package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.SignOutNote
import io.github.yyan115.opentune.playback.WidgetState
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * A phone whose storage is full can refuse a write in the middle of a sign-out or of a sign-in.
 * What was refused is done again, and it never counts as done. The library and each file of
 * preferences are apart, so one can be refused while the others are written.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class RefusedWritesTest {
    private var app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val base: Context = app.baseContext
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private lateinit var tidal: TwoListeners

    private val own = Track("local:230820", "Own", "Me", localUri = "file:///own.flac")
    private val waits = Track("230821", "Waits", "A")

    /** Holds the screens that a test opened. */
    private val screens = ViewModelStore()

    /** What no part of the app caught. On a phone each of these closes the app. */
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val handler = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun open() {
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        PLAYER_SERVICES.forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        ofTheTest(app)
    }

    @After fun close() {
        screens.clear()
        app.replaceTidal(null)
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    /** The session lies in the preferences of the app, as on a phone. */
    private fun ofTheTest(next: OpenTuneApp) {
        val store = SecureSessionStore(next) { key }
        ReflectionHelpers.setField(next, "sessions\$delegate", lazyOf(store))
        tidal = TwoListeners(store)
        next.replaceTidal(tidal.client)
    }

    /** Ends the app and starts it on what is on the disk, which [meanwhile] can change. */
    private fun restart(meanwhile: () -> Unit = {}) {
        screens.clear()
        app = startedAgain(app, base, meanwhile = {
            forgetReadPreferences()
            meanwhile()
        }, prepare = ::ofTheTest)
    }

    private fun loseThePreferences() =
        restart { check(preferenceFile(app, "private_session").delete()) }

    /** Opens the screens, as a start of the app does, and waits until their lists are read. */
    private fun openScreens() {
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        runUntil("the screens") { model.state.value.library.read || uncaught.isNotEmpty() }
        assertTrue("The background", AppThreads.awaitFree(LIMIT_SECONDS * 1_000L))
        assertEquals("What closed the app", emptyList<Throwable>(), uncaught.toList())
        assertEquals("Signed in", tidal.client.signedIn, model.state.value.signedIn)
    }

    private fun preferences(name: String) = base.getSharedPreferences(name, Context.MODE_PRIVATE)

    /** A sign-out of which the library keeps the lists, so that its note stays. */
    private fun cutOffSignOut() {
        app.library.cache("1", "albums", "[]")
        refuse("DELETE", "old.account='1'")
        signOut()
        allow()
        assertNotNull("The note of the sign-out stays", app.library.leaving())
    }

    /** Lets the library refuse a change of its kept answers, as a full one does. */
    private fun refuse(change: String, rows: String, trigger: String = "full") =
        app.library.writableDatabase.execSQL(
            "CREATE TRIGGER $trigger BEFORE $change ON cloud_cache WHEN $rows " +
                "BEGIN SELECT RAISE(ABORT,'full'); END"
        )

    private fun allow(trigger: String = "full") =
        app.library.writableDatabase.execSQL("DROP TRIGGER $trigger")

    private fun signIn(number: String) = onTheSide("the sign-in of $number") {
        tidal.signIn(number)
    }

    private fun trySignIn(number: String) = onTheSide("the try of $number") {
        runCatching { tidal.signIn(number) }
    }

    private fun signOut() {
        val job = app.account.signOut(emptyList())
        runUntil("the sign-out") { job.isCompleted }
    }

    private fun leaveSomething() {
        app.library.save(own)
        app.library.cache("1", "albums", "[]")
        val _ = app.downloads.list.add(listOf(Download(waits)))
        preferences("search").edit().putString("recent", "[\"gift for anna\"]").commit()
        val queue = JsonCodec.encodeTracks(listOf(waits))
        preferences("playback").edit().putString("queue", queue).commit()
        WidgetState.write(app, WidgetState.Snapshot(waits.title, waits.artist, false))
        app.sessions.setScrobbleToken("my-token")
        app.settings.update { it.copy(scrobble = true) }
    }

    /** What the next listener must not find. */
    private fun assertForgotten(refused: String) {
        assertNull("$refused: the kept list", app.library.cache("1", "albums"))
        assertEquals("$refused: waiting downloads", 0, app.downloads.list.rows(0, 10).size)
        assertNull("$refused: the searches", preferences("search").getString("recent", null))
        assertNull("$refused: the queue", preferences("playback").getString("queue", null))
    }

    /** A write of a sign-out that the storage refuses, with what gives the room back. */
    private class Refusal(val name: String, val refuse: () -> Unit, val allow: () -> Unit)

    private fun refusals(): List<Refusal> {
        val files = listOf("private_session", "settings", "search", "playback", "widget")
            .map { name -> Refusal(name, { fill(app, name) }, { makeRoom(app, name) }) }
        val lists = Refusal("the kept lists", { refuse("DELETE", "old.account='1'") }, ::allow)
        // The note of the sign-out is the first write, and nothing after it is written either.
        val note = Refusal(
            "the note",
            {
                refuse("INSERT", "new.kind='leaving'")
                refuse("DELETE", "old.account='1'", "lists")
            },
            {
                allow()
                allow("lists")
            }
        )
        return files + lists + note
    }

    // Fixes: Data of a TIDAL account left after a sign-out with a full storage
    // Fixes the kind (table): Data of a TIDAL account left after a sign-out with a full storage
    @Test fun aSignOutWithARefusedWriteIsDoneAtTheNextStart() {
        for (refusal in refusals()) {
            signIn("1")
            leaveSomething()
            restart()
            refusal.refuse()
            signOut()
            refusal.allow()
            restart()
            assertEquals("${refusal.name}: signed in", false, tidal.client.signedIn)
            assertForgotten(refusal.name)
            assertNull("${refusal.name}: the note goes", app.library.leaving())
        }
    }

    @Test fun aNoteThatCouldNotBeRemovedDoesNotSignOutTheListenerWhoIsBack() {
        signIn("1")
        refuse("DELETE", "old.kind='leaving'")
        signOut()
        signIn("1")
        leaveSomething()
        val queue = JsonCodec.encodeTracks(listOf(own, waits))
        preferences("playback").edit().putString("queue", queue).commit()
        allow()
        restart()
        assertEquals("1", tidal.client.accountId)
        assertEquals("[]", app.library.cache("1", "albums"))
        assertEquals("The downloads that wait", 1, app.downloads.list.rows(0, 10).size)
        assertEquals(
            "[\"gift for anna\"]",
            preferences("search").getString("recent", null)
        )
        assertEquals("The queue", queue, preferences("playback").getString("queue", null))
    }

    // Fixes: Searches, queue and ListenBrainz uploads of a TIDAL account passed on to the next one after a sign-out in 0.8.5
    @Test fun aLoginThatWaitsStaysOffWhenTheSettingsCannotBeWritten() {
        // A download of this phone shows that somebody was signed in, and nothing says who.
        app.library.saveDownload(Track("230830", "D", "A", localUri = "file:///d.flac"), "d")
        app.sessions.setScrobbleToken("my-token")
        app.settings.update { it.copy(scrobble = true) }
        restart()
        fill(app, "settings")
        assertTrue("No sign-in", trySignIn("2").isFailure)
        makeRoom(app, "settings")
        restart()
        assertEquals("The login waits", true, app.sessions.loginHeld)
        assertEquals("The switch", false, app.settings.state.value.scrobble)
        signIn("2")
        assertEquals("The switch", false, app.settings.state.value.scrobble)
        assertEquals("my-token", app.sessions.scrobbleToken())
    }

    // Fixes: Data of a TIDAL account left after a sign-out with a full storage
    @Test fun aSignInThatCannotRemoveTheLoginOfAnotherListenerDoesNotCount() {
        val refused = listOf(
            listOf("private_session"),
            listOf("settings"),
            listOf("private_session", "settings")
        )
        for (files in refused) {
            signIn("1")
            leaveSomething()
            signOut()
            restart()
            files.forEach { fill(app, it) }
            assertTrue("$files: no sign-in", trySignIn("2").isFailure)
            files.forEach { makeRoom(app, it) }
            restart()
            assertEquals("$files: the listener", "1", app.library.listener())
            assertEquals("$files: signed in", false, tidal.client.signedIn)
            signIn("2")
            assertEquals("$files: the listener", "2", app.library.listener())
            assertNull("$files: the token of the one before", app.sessions.scrobbleToken())
            assertEquals("$files: sending", false, app.settings.state.value.scrobble)
            signOut()
        }
    }

    @Test fun aSignInDoesNotCountWhileTheLibraryRefusesTheChangeOfTheListener() {
        signIn("1")
        val download = Track("230822", "Download", "A", localUri = "file:///d.flac")
        app.library.saveDownload(download, "download")
        app.library.setFavorite(download, true)
        app.library.queueScrobble(1, "{}")
        val job = app.account.signOut(listOf(download))
        runUntil("the sign-out") { job.isCompleted }
        refuse("INSERT", "new.kind='listener'")
        assertTrue("No sign-in", trySignIn("2").isFailure)
        assertEquals("Signed in", false, tidal.client.signedIn)
        allow()
        signIn("2")
        assertEquals("The heart of the one before", false, app.library.isFavorite(download.id))
        assertEquals("The plays of the one before", 0, app.library.pendingScrobbles().size)
    }

    /** A sign-in that left the number as it was could be ended by an older note. */
    @Test fun thereIsNoSignInWhileItsNumberCannotBeWritten() {
        signIn("1")
        cutOffSignOut()
        val before = preferences("private_session").getLong("sign_in", 0)
        fill(app, "private_session")
        val entry = onTheSide("the sign-in") { runCatching { app.account.enter("1") } }
        assertTrue("No sign-in", entry.isFailure)
        assertEquals("The number", before, preferences("private_session").getLong("sign_in", 0))
        makeRoom(app, "private_session")
    }

    @Test fun aSignInWorksWhileTheLibraryCannotBeRead() {
        signIn("1")
        leaveSomething()
        cutOffSignOut()
        hideLibrary(app.library, true)
        signIn("2")
        hideLibrary(app.library, false)
        restart()
        openScreens()
        assertEquals("2", tidal.client.accountId)
        assertForgotten("The listener before")
        assertNull("The token of the listener before", app.sessions.scrobbleToken())
    }

    /** The note is in the library, and nothing is left to say when it was written. */
    @Test fun aSignInAfterThePreferencesWereLostKeepsItsSession() {
        signIn("1")
        cutOffSignOut()
        hideLibrary(app.library, true)
        loseThePreferences()
        signIn("1")
        hideLibrary(app.library, false)
        restart()
        assertEquals("1", tidal.client.accountId)
    }

    @Test fun aCutOffSignOutComesToItsEndAlsoWhenThePreferencesWereLost() {
        signIn("1")
        leaveSomething()
        cutOffSignOut()
        loseThePreferences()
        assertNull("The kept list", app.library.cache("1", "albums"))
        assertNull("The note", app.library.leaving())
    }

    @Test fun aStartWithACutOffSignOutAndAnUnreadableLibraryDoesNotForgetTheSignOut() {
        signIn("1")
        leaveSomething()
        // The app ends in the middle of a sign-out: the note is there and the session still is.
        SignOutNote(app).write("1")
        hideLibrary(app.library, true)
        restart()
        openScreens()
        hideLibrary(app.library, false)
        restart()
        assertEquals("Signed in", false, tidal.client.signedIn)
        assertForgotten("The library can be read again")
    }

    /** A write on the main thread holds the screen while the storage is slow. */
    @Test fun aSignInWritesItsNumberAwayFromTheMainThread() {
        signIn("1")
        val onMain = CopyOnWriteArrayList<Boolean>()
        val watched = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val real = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by real {
                    override fun edit(): SharedPreferences.Editor {
                        onMain += Looper.getMainLooper().isCurrentThread
                        return real.edit()
                    }
                }
            }
        }
        val store = SecureSessionStore(watched) { key }
        ReflectionHelpers.setField(app, "sessions\$delegate", lazyOf(store))
        val entry = CoroutineScope(Dispatchers.Main).async { app.account.enter("1") }
        runUntil("the sign-in") { entry.isCompleted }
        runBlocking { entry.await() }
        assertEquals("Each write, and whether it was on the main thread", listOf(false), onMain)
    }

    @Test fun theListenerWhoIsBackKeepsWhatARefusedSignOutHadLeft() {
        signIn("1")
        leaveSomething()
        refuse("DELETE", "old.account='1'")
        signOut()
        allow()
        val search = "[\"made while signed out\"]"
        preferences("search").edit().putString("recent", search).commit()
        signIn("1")
        assertEquals("The kept list", "[]", app.library.cache("1", "albums"))
        assertEquals("The searches", search, preferences("search").getString("recent", null))
    }

    /** Without the songs of the phone, nothing says which songs of the saved queue stay. */
    @Test fun theSavedQueueStaysWholeWhileTheSongsOfThePhoneCannotBeRead() {
        signIn("1")
        val download = Track("230823", "Download", "A", localUri = "file:///d.flac")
        app.library.save(own)
        app.library.saveDownload(download, "download")
        val queue = JsonCodec.encodeTracks(listOf(own, download))
        preferences("playback").edit().putString("queue", queue).commit()
        app.library.writableDatabase.execSQL("ALTER TABLE tracks RENAME TO moved")
        signOut()
        app.library.writableDatabase.execSQL("ALTER TABLE moved RENAME TO tracks")
        restart()
        val queued = preferences("playback").getString("queue", null)
            ?.let { JsonCodec.decodeTracks(it).map(Track::id) }
        assertEquals("The queue", listOf(own.id, download.id), queued)
    }
}
