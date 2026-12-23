package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Listen
import io.github.yyan115.opentune.core.ListenBrainzClient
import io.github.yyan115.opentune.core.ListenUpload
import io.github.yyan115.opentune.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Sends finished listens to ListenBrainz when the listener turned scrobbling on and added a token.
 * Listens wait in a local queue until the server accepts them, so a lost connection loses nothing.
 */
@UnstableApi
class Scrobbler(private val app: OpenTuneApp) {
    private val lock = Mutex()

    /**
     * The login of one listener. A listen is kept and sent with the login that was there when it
     * was heard, so that it never reaches the profile of a listener who came later.
     */
    private inner class Login(val number: Int, server: String, token: String) {
        val client = ListenBrainzClient(app.http, { server }, { token }, BuildConfig.VERSION_NAME)
    }

    // Changes with each listener. A listen is only kept while its number is the present one.
    private val gate = Any()
    private var number = 0

    /** The login that is there now, or null while scrobbling is off or has no token. */
    private fun login(): Login? = synchronized(gate) {
        val settings = app.settings.state.value
        val token = if (settings.scrobble) app.sessions.scrobbleToken() else null
        if (token.isNullOrBlank()) null else Login(number, settings.scrobbleServer, token)
    }

    /** Forgets the login before another listener is signed in. Scrobbling is off from then on. */
    fun forget() = synchronized(gate) {
        number++
        app.sessions.setScrobbleToken("")
        app.settings.update {
            it.copy(scrobble = false, scrobbleServer = Settings().scrobbleServer)
        }
    }

    /** A file without an artist tag has nothing worth sending. */
    private fun sendable(track: Track) = !(
        track.isFile && (
            track.artist.isBlank() || track.artist ==
                app.getString(io.github.yyan115.opentune.R.string.import_unknown_artist)
            )
        )

    suspend fun playingNow(track: Track) {
        if (!sendable(track)) return
        val login = login() ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                login.client.playingNow(track.artist, track.title, track.album, track.durationMs)
            }
                .onFailure {
                    app.debugLog.fault(
                        Fault.SCROBBLE_FAILED,
                        "playing now",
                        it,
                        DebugLog.song(track)
                    )
                }
        }
    }

    suspend fun listened(track: Track, startedAtMs: Long) {
        if (!sendable(track)) return
        val login = login() ?: return
        val queued = withContext(Dispatchers.IO) {
            val listen = Listen(
                startedAtMs / 1000,
                track.artist,
                track.title,
                track.album,
                track.durationMs,
                track.trackNumber
            )
            runCatching {
                val text = login.client.listenJson(listen).toString()
                synchronized(gate) {
                    if (login.number == number) app.library.queueScrobble(listen.listenedAt, text)
                }
            }
                .onFailure {
                    app.debugLog.fault(
                        Fault.SCROBBLE_FAILED,
                        "listen not queued",
                        it,
                        DebugLog.song(track)
                    )
                }.isSuccess
        }
        if (queued) flush()
    }

    /**
     * Sends the queued listens. A batch that the server refuses for good is dropped, and a server
     * that cannot take them at the moment keeps the queue for later. A failure is written down and
     * never reaches the caller.
     */
    suspend fun flush() {
        lock.withLock {
            val login = login() ?: return

            withContext(Dispatchers.IO) {
                runCatching {
                    ListenUpload.flush({
                        app.library.pendingScrobbles(50)
                    }, login.client::submit, app.library::scrobblesSent) { error, dropped ->
                        app.debugLog.fault(
                            Fault.SCROBBLE_FAILED,
                            if (dropped > 0) {
                                "$dropped listens refused for good and removed"
                            } else {
                                "queued listens wait for the next upload"
                            },
                            error
                        )
                    }
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) {
                        throw it
                    } else {
                        app.debugLog.fault(Fault.SCROBBLE_FAILED, "queued listens not sent", it)
                    }
                }
            }
        }
    }

    /**
     * Checks a server address and token that have not been saved yet. Returns the user name, or
     * null for a rejected token.
     */
    suspend fun check(server: String, token: String): String? = withContext(Dispatchers.IO) {
        ListenBrainzClient(app.http, { server }, { token }).validate()
    }
}
