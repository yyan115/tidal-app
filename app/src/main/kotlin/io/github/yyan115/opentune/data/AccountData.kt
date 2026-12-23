package io.github.yyan115.opentune.data

import android.content.Context
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A part of the app that holds something of the account while the app runs, such as the model of
 * the pages. It adds itself to [AccountData], which calls it when the listener signs out.
 */
fun interface AccountHolder {
    /**
     * Forgets everything of the account and ends the work for it. The songs of TIDAL that are on
     * the device, [onDevice], need no account. The job is over once the work writes nothing any
     * more, and null says that nothing ran.
     */
    @MainThread fun forgetAccount(onDevice: Set<String>): Job?
}

/**
 * Counts the accounts that went since the app started. What was made for an account, such as an
 * item of the queue or a list that was read from the library, names the count of its time and is
 * for nobody any more once the count has changed. It changes on the main thread.
 */
object AccountsGone {
    @Volatile var count = 0
        internal set
}

/**
 * The one place that forgets what belongs to the account of TIDAL. The next listener who signs in
 * sees, hears and sends nothing of the one before.
 *
 * What belongs to the device stays: the files, the playlists that were made on it, the plays and
 * the settings. AccountDataRulesTest lists every place where the app keeps something, each with
 * what a sign-out does to it, and it fails for a place that is not listed.
 */
@UnstableApi
class AccountData(private val app: OpenTuneApp) {
    private val holders = CopyOnWriteArraySet<AccountHolder>()

    /** One sign-out at a time, and a sign-in waits for its end, see [settled]. */
    private val turn = Mutex()

    // A sign-out goes on when the screen that asked for it closes.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val signOuts = MutableStateFlow(0)

    /** Changes after each sign-out, once everything is forgotten. */
    val forgotten = signOuts.asStateFlow()

    fun add(holder: AccountHolder) {
        holders += holder
    }

    fun remove(holder: AccountHolder) {
        holders -= holder
    }

    /** See [AccountsGone]. */
    val gone get() = AccountsGone.count

    /** Waits until a sign-out that runs has forgotten everything. */
    suspend fun settled() = turn.withLock { }

    /**
     * Called when the app starts, before anything else of it. A sign-out that the end of the app
     * cut off goes on from its start, and a sign-in waits for its end.
     */
    fun start(): Job = scope.launch { turn.withLock { goOn() } }

    /** Forgets the account whose sign-out began and did not come to its end, if there is one. */
    private suspend fun goOn() {
        var cutOff: String? = null
        stored("sign-out that was cut off not read") { cutOff = app.library.leaving() }
        val account = cutOff ?: return
        app.debugLog.add(DebugLog.Category.APP, "sign-out that was cut off goes on")
        var saved = emptyList<Track>()
        stored("saved songs of the account not read") {
            val ofAccount = app.library.cache(account, "favorites")
                ?.let(JsonCodec::decodeTracks).orEmpty().mapTo(HashSet(), Track::id)
            saved = app.library.localTracks().filter { it.id in ofAccount }
        }
        forget(account, saved) { if (app.tidal.accountId == account) app.tidal.signOut() }
    }

    /**
     * Signs the listener out and forgets the account. The songs of [saved] are saved ones of the
     * account that are on the device. They stay there, marked as saved. A library that cannot be
     * changed keeps what it holds, the fault is written, and the sign-out goes on.
     */
    fun signOut(saved: List<Track>): Job = scope.launch {
        turn.withLock { forget(app.tidal.accountId, saved) { app.tidal.signOut() } }
    }

    /**
     * Called when the app opens with the session of [account]. The library of an earlier version
     * does not know who signed in last, and the one whose session is there is that listener.
     */
    suspend fun opened(account: String) = turn.withLock {
        goOn()
        val last = lastListener()
        if (last != account) {
            if (!last.isNullOrEmpty()) another(last)
            remember(account, same = last == null)
        }
    }

    /**
     * Called before the session of [account] is stored. A sign-out leaves what the same listener
     * finds again after the next sign-in: the login for ListenBrainz and the downloads that are
     * marked as saved. Another listener gets none of it. The library of an earlier version does
     * not know who signed out, and that listener counts as another one.
     */
    suspend fun enter(account: String) = turn.withLock {
        goOn()
        val last = lastListener()
        if (last != account) {
            if (last != LibraryStore.NOBODY) another(last.orEmpty())
            remember(account)
        }
    }

    private suspend fun lastListener(): String? {
        var last: String? = null
        stored("account of the last sign-in not read") { last = app.library.listener() }
        return last
    }

    private suspend fun remember(account: String, same: Boolean = false) =
        stored("rest of the previous account not removed") {
            app.library.changeListener(account, same)
        }

    /** Forgets [account] and what a sign-out leaves for the same listener. */
    private suspend fun another(account: String) {
        // A session can be lost without a sign-out, and nothing was forgotten then.
        forget(account, emptyList()) {}
        // The login goes before the new account is kept. If that fails, this runs again at the
        // next start, and no play reaches the wrong profile until then.
        withContext(Dispatchers.IO) { app.scrobbler.forget() }
        app.debugLog.forgetSongs()
    }

    /** Forgets [account]. Its session ends with [leave], after the downloads have stopped. */
    private suspend fun forget(account: String, saved: List<Track>, leave: () -> Unit) {
        // The end of the app can come at any step. This is what the next start goes on from.
        stored("start of the sign-out not written") { app.library.leave(account) }
        // Nothing downloads without the account. The song that runs stops, and the songs that wait
        // leave the queue before the account is gone, so that none of them asks TIDAL for its
        // address and fails. Files that are complete stay.
        var running: String? = null
        stored("waiting downloads not removed") { running = app.downloads.stopAll() }
        var onDevice = emptySet<String>()
        stored("songs on the device not read") {
            onDevice = app.library.localTracks().mapTo(HashSet(), Track::id)
        }
        withContext(Dispatchers.Main.immediate) {
            leave()
            AccountsGone.count++
            // The offline switch belongs to the account, so it cannot stay on without one.
            app.settings.update { it.copy(offline = false) }
            app.sources.forget(onDevice)
            holders.mapNotNull { it.forgetAccount(onDevice) }
        }.joinAll()
        // Nothing writes for the account from here on, so what is removed stays removed.
        stored("downloads of the account not removed") {
            running = app.downloads.stopAll() ?: running
            app.downloads.list.removeFailed()
        }
        stored("parts of cancelled downloads not removed") { app.downloads.dropKept(running) }
        stored("songs of the account not kept") { app.library.forgetAccount(account, saved) }
        stored("covers of the account not removed", Fault.FILE_DELETE_FAILED) {
            KeptPictures.keepOnly(app, app.library.covers())
        }
        stored("streamed audio not removed", Fault.FILE_DELETE_FAILED) {
            app.sources.clearStreamingCache()
        }
        app.getSharedPreferences(SEARCHES, Context.MODE_PRIVATE).edit().clear().apply()
        stored("preferences not written") { writePreferences() }
        stored("end of the sign-out not written") { app.library.left() }
        signOuts.value++
    }

    /**
     * Writes what is still on its way into the files of the preferences. Until then the end of the
     * app would bring back what was removed from them.
     */
    private fun writePreferences() = File(app.dataDir, "shared_prefs").list().orEmpty()
        .filter { it.endsWith(".xml") }.forEach { file ->
            val name = file.removeSuffix(".xml")
            check(app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().commit()) {
                "The preferences $name are not written."
            }
        }

    /** Changes what is stored on the device, off the main thread. A failure is written. */
    private suspend fun stored(
        failure: String,
        fault: Fault = Fault.LIBRARY_WRITE_FAILED,
        change: () -> Unit
    ) = withContext(Dispatchers.IO) {
        try {
            change()
        } catch (error: Exception) {
            app.debugLog.fault(fault, failure, error)
        }
    }

    companion object {
        /** The file of the preferences that holds the recent searches. */
        const val SEARCHES = "search"
    }
}
