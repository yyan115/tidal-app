package io.github.yyan115.opentune.data

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Listen
import io.github.yyan115.opentune.core.ListenBrainzClient
import io.github.yyan115.opentune.core.ListenUpload
import io.github.yyan115.opentune.core.ServerPause
import io.github.yyan115.opentune.core.Track
import java.security.MessageDigest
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
    private val pause = ServerPause(SystemClock::elapsedRealtime)
    private val client by lazy {
        ListenBrainzClient(app.http, {
            app.settings.state.value.scrobbleServer
        }, { app.sessions.scrobbleToken() }, BuildConfig.VERSION_NAME)
    }

    /** A login that waits is never used, also when the settings say that scrobbling is on. */
    val enabled: Boolean get() = app.settings.state.value.scrobble && !app.sessions.loginHeld &&
        !app.sessions.scrobbleToken().isNullOrBlank()

    /**
     * Turns scrobbling off and lets the login and the listens that wait stay, because nobody can
     * say whose they are. [claim] gives them back or removes them. [listensWait] says whether
     * there are such listens.
     */
    fun hold(listensWait: Boolean) {
        if (listensWait || app.sessions.storesScrobbleToken) {
            // A token that cannot be read at the moment is compared when it is claimed.
            val token = app.sessions.scrobbleToken()
            val server = app.settings.state.value.scrobbleServer
            app.sessions.heldLogin = token?.let { print(server, it) }.orEmpty()
        }
        app.settings.update { it.copy(scrobble = false) }
    }

    /**
     * Keeps the token that the listener set, before the rest of it is kept. A login that waits is
     * theirs again when they switch it on as it is, and its listens go out. With another server or
     * token its listens are removed, so that they reach no other profile. The token is stored
     * first, so that a token which cannot be stored removes nothing.
     */
    fun claim(enabled: Boolean, server: String, token: String) {
        val waiting = app.sessions.heldLogin
        val another = waiting != null && waiting.ifEmpty {
            print(app.settings.state.value.scrobbleServer, app.sessions.scrobbleToken().orEmpty())
        } != print(server, token.trim())
        app.sessions.setScrobbleToken(token)
        if (waiting == null) return
        if (another) app.library.clearScrobbles()
        if (enabled || another) app.sessions.heldLogin = null
    }

    /** Puts the settings right for a login that waits, when they could not be written. */
    fun restore() {
        if (app.sessions.loginHeld) app.settings.update { it.copy(scrobble = false) }
    }

    /** Tells a server and token from others without keeping the token twice. */
    private fun print(server: String, token: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$server\n$token".toByteArray()).joinToString("") { "%02x".format(it) }

    /** A file without an artist tag has nothing worth sending. */
    private fun sendable(track: Track) = !(
        track.isFile && (
            track.artist.isBlank() || track.artist ==
                app.getString(io.github.yyan115.opentune.R.string.import_unknown_artist)
            )
        )

    suspend fun playingNow(track: Track) {
        if (!enabled || !sendable(track) || !pause.over) return
        withContext(Dispatchers.IO) {
            runCatching {
                client.playingNow(track.artist, track.title, track.album, track.durationMs)
            }
                .onFailure {
                    pause.startAfter(it)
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
        if (!enabled || !sendable(track)) return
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
                app.library.queueScrobble(listen.listenedAt, client.listenJson(listen).toString())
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
     * that cannot take them at the moment keeps the queue for later. The upload is left out while
     * the server wants to be left alone. A failure is written down and never reaches the caller.
     */
    suspend fun flush() {
        if (!enabled || !pause.over) return
        lock.withLock {
            // The upload before this one can have been told to wait.
            if (!pause.over) return
            withContext(Dispatchers.IO) {
                runCatching {
                    ListenUpload.flush({
                        app.library.pendingScrobbles(50)
                    }, client::submit, app.library::scrobblesSent) { error, dropped ->
                        pause.startAfter(error)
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
