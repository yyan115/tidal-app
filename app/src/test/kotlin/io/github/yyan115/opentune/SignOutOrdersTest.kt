package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.data.AccountData
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.SignOutNote
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/**
 * Every order of three events after a sign-in, and after a sign-out that did not come to its end.
 * Then the storage works again and the app starts. The listener who signed in last is still signed
 * in, and a sign-out that began after that sign-in has come to its end.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SignOutOrdersTest {
    private enum class Event {
        SIGN_OUT,

        /** The library keeps the lists of the account, so the sign-out stays open. */
        CUT_OFF_SIGN_OUT,

        /** The app is ended right after the note of a sign-out is written. */
        END_IN_A_SIGN_OUT,
        SIGN_IN,
        SIGN_IN_OF_ANOTHER,
        START,
        LOSE_PREFERENCES,

        /** The library cannot be read from here on, or it can again. */
        LIBRARY,

        /** The preferences of the session refuse each write from here on, or there is room. */
        PREFERENCES
    }

    private val app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private lateinit var tidal: TwoListeners

    private var running = false
    private var hidden = false
    private var full = false

    /** The listener who must be signed in at the end. */
    private var stays: String? = null

    /** Whose sign-out began since the last sign-in, as each of the two places remembers it. */
    private var leftInLibrary: String? = null
    private var leftInPreferences: String? = null

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        end()
    }

    @After fun close() = app.replaceTidal(null)

    // One test for each first event, so that the parts of the many runs share them.
    @Test fun everyOrderHoldsAfterASignOut() = everyOrderHolds(Event.SIGN_OUT)

    @Test fun everyOrderHoldsAfterACutOffSignOut() = everyOrderHolds(Event.CUT_OFF_SIGN_OUT)

    @Test fun everyOrderHoldsAfterAnEndInASignOut() = everyOrderHolds(Event.END_IN_A_SIGN_OUT)

    @Test fun everyOrderHoldsAfterASignIn() = everyOrderHolds(Event.SIGN_IN)

    @Test fun everyOrderHoldsAfterASignInOfAnother() = everyOrderHolds(Event.SIGN_IN_OF_ANOTHER)

    @Test fun everyOrderHoldsAfterAStart() = everyOrderHolds(Event.START)

    @Test fun everyOrderHoldsAfterThePreferencesWereLost() = everyOrderHolds(Event.LOSE_PREFERENCES)

    @Test fun everyOrderHoldsWithALibraryThatCannotBeRead() = everyOrderHolds(Event.LIBRARY)

    @Test fun everyOrderHoldsWithPreferencesThatRefuseEachWrite() = everyOrderHolds(
        Event.PREFERENCES
    )

    /** No order that begins with [a] ends a later session or forgets a sign-out. */
    private fun everyOrderHolds(a: Event) {
        val events = Event.entries
        val toggles = setOf(Event.LIBRARY, Event.PREFERENCES)
        val orders = events.flatMap { b -> events.map { c -> listOf(a, b, c) } }
            .filter { (_, b, c) -> a != b && b != c && c !in toggles }
        val wrong = mutableListOf<String>()
        for (first in listOf(emptyList(), listOf(Event.CUT_OFF_SIGN_OUT))) {
            for (order in orders.map { first + it }) {
                runCatching { run(order) }.onFailure { wrong += "$order: ${it.message}" }
            }
        }
        assertEquals("${wrong.size} orders break a promise", emptyList<String>(), wrong.take(SHOWN))
    }

    private fun run(order: List<Event>) {
        startOver()
        order.forEach(::perform)
        theStorageWorks()
        restart()
        val signedIn = app.tidal.accountId
        val left = leftInLibrary ?: leftInPreferences
        val listener = stays
        if (listener != null) {
            assertEquals("The listener who signed in last", listener, signedIn)
            val other = if (listener == "1") "2" else "1"
            assertNull("What the other one left", app.library.cache(other, "albums"))
        } else if (left != null) {
            assertEquals("Signed in after a sign-out that began", "", signedIn)
            assertNull("The lists after a sign-out", app.library.cache(left, "albums"))
        }
    }

    private fun perform(event: Event) = when (event) {
        Event.SIGN_OUT -> signOut(cutOff = false)

        Event.CUT_OFF_SIGN_OUT -> signOut(cutOff = true)

        Event.END_IN_A_SIGN_OUT -> endInASignOut()

        Event.SIGN_IN -> signIn("1")

        Event.SIGN_IN_OF_ANOTHER -> signIn("2")

        Event.START -> restart()

        Event.LOSE_PREFERENCES -> losePreferences()

        Event.LIBRARY -> {
            hidden = !hidden
            hideLibrary(app.library, hidden)
        }

        Event.PREFERENCES -> {
            full = !full
            if (full) fill(app, SESSION) else makeRoom(app, SESSION)
        }
    }

    private fun theStorageWorks() {
        if (hidden) perform(Event.LIBRARY)
        if (full) perform(Event.PREFERENCES)
    }

    /** A phone on which nobody was before, and then the sign-in of the first listener. */
    private fun startOver() {
        theStorageWorks()
        end { val _ = preferenceFile(app, SESSION).delete() }
        app.library.writableDatabase.delete("cloud_cache", null, null)
        stays = null
        leftInLibrary = null
        leftInPreferences = null
        signIn("1")
    }

    /**
     * Ends the process. What it held in memory is gone, and so is what a full storage refused.
     * [meanwhile] can change what is on the phone.
     */
    private fun end(meanwhile: () -> Unit = {}) {
        forgetReadPreferences()
        if (full) makeRoom(app, SESSION)
        meanwhile()
        val store = SecureSessionStore(app) { key }
        ReflectionHelpers.setField(app, "sessions\$delegate", lazyOf(store))
        ReflectionHelpers.setField(app, "account\$delegate", lazyOf(AccountData(app)))
        tidal = TwoListeners(store)
        app.replaceTidal(tidal.client)
        if (full) fill(app, SESSION)
        running = false
    }

    /** What the app does when it starts, with the call of the screens. */
    private fun start() {
        if (running) return
        running = true
        val job = app.account.start()
        runUntil("the start") { job.isCompleted }
        val account = app.tidal.accountId
        if (account.isNotBlank()) onTheSide("the screens") { app.account.opened(account) }
    }

    private fun restart() {
        end()
        start()
    }

    private fun losePreferences() {
        end { val _ = preferenceFile(app, SESSION).delete() }
        stays = null
        leftInPreferences = null
        start()
    }

    /** The screens offer a sign-in only when nobody is signed in. */
    private fun signIn(number: String) {
        start()
        if (app.tidal.accountId.isNotBlank()) return
        val done = onTheSide("the sign-in") { runCatching { tidal.signIn(number) }.isSuccess }
        assertEquals("A sign-in works whenever the preferences take it", !full, done)
        if (!done) return
        stays = number
        leftInLibrary = null
        leftInPreferences = null
        if (!hidden) app.library.cache(number, "albums", "[]")
    }

    private fun signOut(cutOff: Boolean) {
        start()
        val account = app.tidal.accountId
        if (account.isBlank()) return
        val refused = cutOff && !hidden
        if (refused) {
            app.library.writableDatabase.execSQL(
                "CREATE TRIGGER cut BEFORE DELETE ON cloud_cache WHEN old.account IN ('1','2') " +
                    "BEGIN SELECT RAISE(ABORT,'full'); END"
            )
        }
        val job = app.account.signOut(emptyList())
        runUntil("the sign-out") { job.isCompleted }
        if (refused) app.library.writableDatabase.execSQL("DROP TRIGGER cut")
        began(account)
    }

    private fun endInASignOut() {
        start()
        val account = app.tidal.accountId
        if (account.isBlank()) return
        // A note that neither place takes is no sign-out yet, and the session stays.
        if (runCatching { SignOutNote(app).write(account) }.isSuccess) began(account)
        end()
    }

    private fun began(account: String) {
        stays = null
        leftInLibrary = account.takeUnless { hidden }
        leftInPreferences = account.takeUnless { full }
    }

    private companion object {
        const val SESSION = "private_session"

        /** A broken rule breaks many orders, and a few of them show it. */
        const val SHOWN = 8
    }
}
