package io.github.yyan115.opentune.data

import android.content.Context
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Track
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

    /** Waits until a sign-out that runs has forgotten everything. */
    suspend fun settled() = turn.withLock { }

    /**
     * Signs the listener out and forgets the account. The songs of [saved] are saved ones of the
     * account that are on the device. They stay there, marked as saved. A library that cannot be
     * changed keeps what it holds, the fault is written, and the sign-out goes on.
     */
    fun signOut(saved: List<Track>): Job = scope.launch {
        turn.withLock { forget(app.tidal.accountId, saved) { app.tidal.signOut() } }
    }

    /**
     * Called before the session of [account] is stored, and when the app starts with it. A sign-out
     * leaves what the same listener finds again after the next sign-in: the login for ListenBrainz
     * and the downloads that are marked as saved. Another listener gets none of it.
     */
    suspend fun enter(account: String) = turn.withLock {
        var last: String? = null
        stored("account of the last sign-in not read") { last = app.library.listener() }
        val before = last
        if (before == account) return@withLock
        if (before != null) {
            // A session can be lost without a sign-out, and nothing was forgotten then.
            forget(before, emptyList()) {}
            // The login goes before the new account is kept. If that fails, this runs again at the
            // next start, and no play reaches the wrong profile until then.
            app.sessions.setScrobbleToken("")
            app.settings.update {
                it.copy(scrobble = false, scrobbleServer = Settings().scrobbleServer)
            }
        }
        stored("rest of the previous account not removed") { app.library.changeListener(account) }
    }

    /** Forgets [account]. Its session ends with [leave], after the downloads have stopped. */
    private suspend fun forget(account: String, saved: List<Track>, leave: () -> Unit) {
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
            // The offline switch belongs to the account, so it cannot stay on without one.
            app.settings.update { it.copy(offline = false) }
            holders.mapNotNull { it.forgetAccount(onDevice) }
        }.joinAll()
        // Nothing writes for the account from here on, so what is removed stays removed.
        stored("downloads of the account not removed") {
            running = app.downloads.stopAll() ?: running
            app.downloads.list.removeFailed()
        }
        stored("parts of cancelled downloads not removed") { app.downloads.dropKept(running) }
        stored("songs of the account not kept") { app.library.forgetAccount(account, saved) }
        stored("streamed audio not removed", Fault.FILE_DELETE_FAILED) {
            app.sources.clearStreamingCache()
        }
        app.getSharedPreferences(SEARCHES, Context.MODE_PRIVATE).edit().clear().apply()
        signOuts.value++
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
