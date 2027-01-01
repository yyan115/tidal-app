package io.github.yyan115.opentune.data

import android.content.Context
import android.net.Uri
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
    private val note = SignOutNote(app)

    /** One sign-out at a time, and a sign-in waits for its end, see [settled]. */
    private val turn = Mutex()

    // A sign-out goes on when the screen that asked for it closes.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + libraryGuard({ app.debugLog })
    )

    private val signOuts = MutableStateFlow(0)

    /** Changes after each sign-out, once everything is forgotten. */
    val forgotten = signOuts.asStateFlow()

    /**
     * Counts the accounts that went. It changes on the main thread in the moment in which the
     * holders forget. What was read from the device before that can hold something of the account,
     * so whoever reads compares the count before and after.
     */
    @Volatile var gone = 0
        private set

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
     * Called when the app starts, before any other part of it. A sign-out that did not come to its
     * end, because the app was ended or a write was refused, is done again from its start, and a
     * sign-in and a saved queue wait for that.
     */
    fun start(): Job = scope.launch {
        turn.withLock {
            goOn()
            stored("login for ListenBrainz not switched off") { app.scrobbler.restore() }
        }
    }

    /**
     * Called when a damaged library is in use again. A sign-out that could not reach it goes on,
     * and after that the downloads that wait.
     */
    fun libraryIsBack(): Job = scope.launch {
        turn.withLock { goOn() }
        app.downloads.goOn()
    }

    /**
     * Finishes the sign-outs that did not come to their end, except for the one of [signingIn]:
     * its listener is back, and keeps what is theirs.
     */
    private suspend fun goOn(signingIn: String? = null) {
        val open = read("sign-out that was cut off not read") { note.open() }.orEmpty()
        for (account in open.filter { it != signingIn }) finish(account, signingIn != null)
    }

    private suspend fun finish(account: String, signingIn: Boolean) {
        app.debugLog.add(DebugLog.Category.APP, "sign-out that was cut off goes on")
        val saved = read("saved songs of the account not read") {
            val ofAccount = app.library.cache(account, "favorites")
                ?.let(JsonCodec::decodeTracks).orEmpty().mapTo(HashSet(), Track::id)
            app.library.localTracks().filter { it.id in ofAccount }
        }
        forget(account, saved.orEmpty(), noted = true) {
            // A note counts only while no sign-in came after it, so a session that is stored and
            // cannot be read at the moment is the one that was being signed out. A sign-in that
            // runs writes its own over it. Without a session it goes on.
            val unread = !signingIn && app.sessions.storesSession && app.sessions.read() == null
            if (unread || (account.isNotBlank() && app.tidal.accountId == account)) {
                app.tidal.signOut()
            }
        }
    }

    /**
     * Signs the listener out and forgets the account. The songs of [saved] are saved ones of the
     * account that are on the device. They stay there, marked as saved. A library that cannot be
     * changed keeps what it holds, the fault is written, and the sign-out goes on.
     */
    fun signOut(saved: List<Track>): Job = scope.launch {
        turn.withLock {
            forget(app.tidal.accountId, saved, noted = true) { app.tidal.signOut() }
        }
    }

    /**
     * Called when the app opens with the session of [account]. A library that does not say who
     * signed in last is one of version 0.8.5 or earlier, and that was then the listener who is
     * signed in.
     */
    suspend fun opened(account: String) = turn.withLock {
        val last = last() ?: return@withLock
        val before = if (last.account == null) Before.SAME_OR_NOBODY else Before.ANOTHER
        change(account, last.account, before)
    }

    /**
     * Called before the session of [account] is stored. A sign-out leaves what the same listener
     * finds again after the next sign-in: the login for ListenBrainz and the downloads that are
     * marked as saved. Another listener gets none of it. A listener who may be another one, and
     * about whom nobody can say it, keeps what is of nobody in particular and the login, which
     * waits switched off. This throws, and there is no sign-in, as long as something of the
     * listener before cannot be removed.
     */
    suspend fun enter(account: String) = turn.withLock {
        // A sign-out that could not be written to its end is tried again.
        goOn(signingIn = account)
        val last = last()
        // What the listener before left is in a damaged library until it is repaired.
        check(last != null || !app.library.waits) { "The damaged library is not repaired." }
        if (last != null) {
            val before = if (last.account == null) unknownBefore(account) else Before.ANOTHER
            check(change(account, last.account, before)) {
                "What the account before left is not removed."
            }
        }
        // A sign-out took the marks of the saved songs. The ones whose change still waits for TIDAL
        // are saved on the screens again, as their listener left them.
        stored("waiting saved songs not marked") { app.library.markWaiting(account) }
        // A note that stays is of a sign-out before this sign-in, and must not end it.
        withContext(Dispatchers.IO) { note.overtake() }
    }

    /** What can be said about the listener before this one. */
    private enum class Before { SAME_OR_NOBODY, UNKNOWN, ANOTHER }

    /** The account that signed in last, which is null when the library does not say. */
    private class Last(val account: String?)

    /** The last listener, or null when the library cannot be read, which forgets nothing. */
    private suspend fun last(): Last? =
        read("account of the last sign-in not read") { Last(app.library.listener()) }

    /** For a library that does not say who signed in last. */
    private suspend fun unknownBefore(account: String): Before {
        // Kept lists name their account, and a lost session leaves them.
        val named = read("account of the kept lists not read") { app.library.onlyAccount() }
        return if (named != account && hadListener()) Before.UNKNOWN else Before.SAME_OR_NOBODY
    }

    /**
     * Whether somebody signed in before. Nothing that a restored backup, a heart or a setting can
     * leave counts, so that whoever never had an account keeps everything.
     */
    private suspend fun hadListener(): Boolean = read("signs of an earlier sign-in not read") {
        app.library.hadAccount() || app.library.localTracks().any(::heldWithoutARecord)
    } == true ||
        read("earlier sign-in not read from the log") { app.debugLog.showsSignIn() } == true

    /**
     * Whether this phone holds the download of [song] in a form that has no record of its file:
     * the segments of version 0.7.0 and earlier, or the one file that version 0.6.4 and earlier
     * kept in the folder of the app. A backup of another phone names nothing that is here.
     */
    private fun heldWithoutARecord(song: Track): Boolean {
        val address = Uri.parse(song.localUri ?: return false)
        return when (address.scheme) {
            "opentune-offline" -> app.sources.offlineFile(song.id).exists()

            "file" -> {
                val file = File(address.path.orEmpty())
                file.parentFile == File(app.filesDir, "downloads") && file.isFile
            }

            else -> false
        }
    }

    /**
     * Keeps [account] as the one that signed in last. [before] says what of [last] goes first.
     * False when something of it could not be written.
     */
    private suspend fun change(account: String, last: String?, before: Before): Boolean {
        if (last == account) return true
        if (before == Before.UNKNOWN) {
            // The login waits before anything else, so that no play of this listener reaches
            // another profile, also when the app ends at any step.
            val listens = read("waiting listens not read") {
                app.library.pendingScrobbles(1).isNotEmpty()
            }
            app.scrobbler.hold(listensWait = listens != false)
            if (!stored("preferences not written") { writePreferences() }) return false
        }
        // A session can be lost without a sign-out, and nothing was forgotten then.
        val another = before != Before.SAME_OR_NOBODY
        if (another && !forget(last.orEmpty(), emptyList(), noted = false) {}) return false
        // A login that waits is not the login of the listener before this one.
        if (before == Before.ANOTHER && !app.sessions.loginHeld) {
            // The login goes before the new account is kept. If that fails, this runs again, and
            // no play reaches the wrong profile until then.
            val removed = stored("login for ListenBrainz not removed") {
                app.scrobbler.forget()
                writePreferences()
            }
            if (!removed) return false
        }
        val keep = app.sessions.loginHeld
        val kept = stored("rest of the previous account not removed") {
            app.library.changeListener(account, another, keepListens = keep)
        }
        // With nothing to forget, the next start keeps the listener.
        return kept || !another
    }

    /**
     * Forgets [account] and says whether every step of it was written. Its session ends with
     * [leave], after the downloads have stopped. With [noted] the next start does it again when a
     * step was not written or the app was ended, and the note of it goes only after the last one.
     */
    @IgnorableReturnValue
    private suspend fun forget(
        account: String,
        saved: List<Track>,
        noted: Boolean,
        leave: () -> Unit
    ): Boolean {
        val steps = Steps()
        // The app can end at any step. The next start goes on from this note.
        if (noted) steps.run("start of the sign-out not written") { note.write(account) }
        // Nothing downloads without the account. The song that runs stops, and the songs that wait
        // leave the queue before the account is gone, so that none of them asks TIDAL for its
        // address and fails. Files that are complete stay.
        var running: String? = null
        steps.run("waiting downloads not removed") { running = app.downloads.stopAll() }
        var songs = emptyList<Track>()
        val read = steps.run("songs on the device not read") { songs = app.library.localTracks() }
        val onDevice = songs.mapTo(HashSet(), Track::id)
        var playerThere = false
        withContext(Dispatchers.Main.immediate) {
            leave()
            gone++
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
            app.sources.forget(onDevice)
            playerThere = queueKeeper != null
            holders.mapNotNull { it.forgetAccount(onDevice) }
        }.joinAll()
        // A player takes the songs out of its own queue. Without one, nobody holds the saved
        // queue. Without the songs of the device it cannot be said which of its songs stay.
        if (!playerThere && read) {
            steps.run("songs of the account not removed from the saved queue") {
                SavedQueueFiles(app).keepOnly(app.debugLog) {
                    staysWithoutAccount(it.id, onDevice)
                }
            }
        }
        // Nothing writes for the account from here on, so what is removed stays removed.
        steps.run("downloads of the account not removed") {
            running = app.downloads.stopAll() ?: running
            app.downloads.list.removeFailed()
        }
        steps.run("songs of the account not kept") { app.library.forgetAccount(account, saved) }
        steps.run("damaged library not removed") { app.library.forgetDamaged() }
        // The files of parts and of streamed audio show nothing of the account to anybody, so a
        // failure to remove them keeps no sign-out and no sign-in waiting. Each start of the app
        // removes the parts that are left.
        stored("parts of cancelled downloads not removed") { app.downloads.dropKept(running) }
        stored("streamed audio not removed", Fault.FILE_DELETE_FAILED) {
            app.sources.clearStreamingCache()
        }
        steps.run("preferences not written") { writePreferences() }
        // A write that was refused is tried again at the next start, so the note stays for it.
        if (noted && steps.written) {
            steps.run("end of the sign-out not written") { note.remove() }
        }
        signOuts.value++
        return steps.written
    }

    /** The steps of one change of the stored data, and whether every one of them was written. */
    private inner class Steps {
        var written = true
            private set

        @IgnorableReturnValue
        suspend fun run(
            failure: String,
            fault: Fault = Fault.LIBRARY_WRITE_FAILED,
            change: () -> Unit
        ): Boolean = stored(failure, fault, change).also { if (!it) written = false }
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

    /**
     * Changes what is stored on the device, off the main thread, and says whether it was written.
     * A failure goes into the log.
     */
    @IgnorableReturnValue
    private suspend fun stored(
        failure: String,
        fault: Fault = Fault.LIBRARY_WRITE_FAILED,
        change: () -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            change()
            true
        } catch (error: Exception) {
            app.debugLog.fault(fault, failure, error)
            false
        }
    }

    companion object {
        /** The file of the preferences that holds the recent searches. */
        const val SEARCHES = "search"
    }
}
