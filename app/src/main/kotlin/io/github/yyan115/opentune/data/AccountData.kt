package io.github.yyan115.opentune.data

import android.content.Context
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.NowPlayingWidget
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.playback.WidgetState
import io.github.yyan115.opentune.playback.staysWithoutAccount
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
        if (queueKeeper === holder) queueKeeper = null
    }

    /** The holder that has the queue of the player, while the player is there. */
    private var queueKeeper: AccountHolder? = null

    /** Adds the player. It takes the songs of the account out of its queue and saves the rest. */
    fun addPlayer(holder: AccountHolder) {
        queueKeeper = holder
        add(holder)
    }

    /** Waits until a sign-out that runs has forgotten everything. */
    suspend fun settled() = turn.withLock { }

    /**
     * Called when the app starts, before any other part of it. A sign-out that the end of the app
     * cut off is done again from its start, and a sign-in and a saved queue wait for that.
     */
    fun start(): Job = scope.launch { turn.withLock { goOn() } }

    /** Forgets the account whose sign-out began and did not come to its end, if there is one. */
    private suspend fun goOn() {
        val account = read("sign-out that was cut off not read") { app.library.leaving() } ?: return
        app.debugLog.add(DebugLog.Category.APP, "sign-out that was cut off goes on")
        val saved = read("saved songs of the account not read") {
            val ofAccount = app.library.cache(account, "favorites")
                ?.let(JsonCodec::decodeTracks).orEmpty().mapTo(HashSet(), Track::id)
            app.library.localTracks().filter { it.id in ofAccount }
        }
        forget(account, saved.orEmpty()) {
            // Without an account there is no session, and a sign-in that runs goes on.
            if (account.isNotBlank() && app.tidal.accountId == account) app.tidal.signOut()
        }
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
     * Called before the session of [account] is stored, and when the app starts with it. A sign-out
     * leaves what the same listener finds again after the next sign-in: the login for ListenBrainz
     * and the downloads that are marked as saved. Another listener gets none of it.
     */
    suspend fun enter(account: String) = turn.withLock {
        // A note that could not be removed would end the session of this sign-in at the next start.
        goOn()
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
            stored("preferences not written") { writePreferences() }
        }
        stored("rest of the previous account not removed") { app.library.changeListener(account) }
    }

    /** Forgets [account]. Its session ends with [leave], after the downloads have stopped. */
    private suspend fun forget(account: String, saved: List<Track>, leave: () -> Unit) {
        // The app can end at any step. The next start goes on from this note.
        stored("start of the sign-out not written") { app.library.leave(account) }
        // Nothing downloads without the account. The song that runs stops, and the songs that wait
        // leave the queue before the account is gone, so that none of them asks TIDAL for its
        // address and fails. Files that are complete stay.
        var running: String? = null
        stored("waiting downloads not removed") { running = app.downloads.stopAll() }
        var songs = emptyList<Track>()
        stored("songs on the device not read") { songs = app.library.localTracks() }
        val onDevice = songs.mapTo(HashSet(), Track::id)
        var playerThere = false
        withContext(Dispatchers.Main.immediate) {
            leave()
            // The offline switch belongs to the account, so it cannot stay on without one.
            app.settings.update { it.copy(offline = false) }
            // The searches go before the screens forget, so that a screen which opens from here on
            // reads none.
            app.getSharedPreferences(SEARCHES, Context.MODE_PRIVATE).edit().clear().apply()
            // The widget names the song that played last. A song of the phone stays on it, and a
            // player writes it again from what it keeps.
            if (!WidgetState.shows(app, songs)) {
                WidgetState.clear(app)
                NowPlayingWidget.refresh(app)
            }
            SavedQueueFiles(app).forgetSource(songsToo = false)
            playerThere = queueKeeper != null
            holders.mapNotNull { it.forgetAccount(onDevice) }
        }.joinAll()
        // A player takes the songs out of its own queue. Without one, nobody holds the saved queue.
        if (!playerThere) {
            stored("songs of the account not removed from the saved queue") {
                SavedQueueFiles(app).keepOnly(app.debugLog) {
                    staysWithoutAccount(it.id, onDevice)
                }
            }
        }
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
        stored("preferences not written") { writePreferences() }
        stored("end of the sign-out not written") { app.library.left() }
        signOuts.value++
    }

    /**
     * Waits until every change of the preferences is on the device. Android writes them later, and
     * the end of the app would bring back what was removed.
     */
    private fun writePreferences() = File(app.dataDir, "shared_prefs").list().orEmpty()
        .filter { it.endsWith(".xml") }.map { it.removeSuffix(".xml") }.forEach { name ->
            check(app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().commit()) {
                "The preferences $name are not written."
            }
        }

    /** Reads what is stored on the device, as [stored] does. A failure gives null. */
    private suspend fun <T> read(failure: String, from: () -> T): T? {
        var found: T? = null
        stored(failure, Fault.LIBRARY_UNREADABLE) { found = from() }
        return found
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
