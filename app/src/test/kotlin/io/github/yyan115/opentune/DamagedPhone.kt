package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.AccountData
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.SecureSessionStore
import java.io.File
import javax.crypto.KeyGenerator
import org.robolectric.util.ReflectionHelpers

/**
 * A phone with one library, which a test damages, and with two listeners. The test starts a
 * WorkManager for the queue of the downloads.
 */
@UnstableApi
internal class DamagedPhone {
    val app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    val path = app.getDatabasePath("library.db")
    val storage = FailingStorage()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private lateinit var tidal: TwoListeners

    /** How often a damaged library was repaired. */
    var repairs = 0
        private set

    val library get() = app.library
    val account get() = app.tidal.accountId

    fun close() {
        app.library.close()
        app.replaceTidal(null)
    }

    /** A new library on a phone on which nobody is signed in. */
    fun startOver() {
        storage.room = null
        storage.refuses = { false }
        restart {
            val _ = preferenceFile(app, "private_session").delete()
            DamagedLibraries.remove(path)
            // The log of many orders is long, and it is cut when it is full.
            val _ = File(app.filesDir, "debug/events.log").delete()
        }
        // A sign-in finds in the log that somebody was here before.
        app.debugLog.add(DebugLog.Category.APP, DebugLog.SIGNED_IN)
    }

    /** Ends the process of the app and starts it, with [meanwhile] in between. */
    fun restart(meanwhile: () -> Unit = {}) {
        app.library.close()
        forgetReadPreferences()
        meanwhile()
        val store = LibraryStore(app, path.name, LibraryDamage(path, storage) { _, _ -> })
        store.repaired = {
            repairs++
            val _ = app.account.libraryIsBack()
        }
        replace("library", store)
        val sessions = SecureSessionStore(app) { key }
        replace("sessions", sessions)
        replace("account", AccountData(app))
        replace("downloads", Downloads(app))
        tidal = TwoListeners(sessions)
        app.replaceTidal(tidal.client)
        val job = app.account.start()
        runUntil("the start") { job.isCompleted }
        if (account.isNotBlank()) onTheSide("the screens") { app.account.opened(account) }
    }

    private fun replace(name: String, value: Any) =
        ReflectionHelpers.setField(app, "$name\$delegate", lazyOf(value))

    fun signIn(number: String): Boolean =
        onTheSide("the sign-in") { runCatching { tidal.signIn(number) }.isSuccess }

    fun signOut() {
        val job = app.account.signOut(emptyList())
        runUntil("the sign-out") { job.isCompleted }
    }

    /** Loses the session without a sign-out, as after the keystore lost its key. */
    fun loseSession() = tidal.loseSession()

    /** Waits until a sign-out that goes on after a repair has come to its end. */
    fun settle() {
        val job = app.account.libraryIsBack()
        runUntil("the sign-out that goes on") { job.isCompleted }
    }

    companion object {
        fun song(number: Int) = Track("$number", "Song $number", "Artist")

        /** A song of a file of the listener, which needs no account. */
        val own = Track("local:own", "Own", "Artist", localUri = "content://music/own")
    }
}
