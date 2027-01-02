package io.github.yyan115.opentune.data

import android.os.SystemClock
import android.security.NetworkSecurityPolicy
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Listen
import io.github.yyan115.opentune.core.ListenBrainzClient
import io.github.yyan115.opentune.core.ListenUpload
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ScrobbleServer
import io.github.yyan115.opentune.core.ServerPause
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Sends finished listens to ListenBrainz when the listener turned scrobbling on and added a token,
 * and the song that is heard as the one playing now. Listens wait in a local queue until the server
 * accepts them, so a lost connection loses nothing.
 */
@UnstableApi
class Scrobbler(private val app: OpenTuneApp) {
    private val lock = Mutex()
    private val pause = ServerPause(SystemClock::elapsedRealtime)

    /**
     * The switch, the server and the token belong together, so they change and are read as one. The
     * library is never used under this lock, because the main thread takes it.
     */
    private val login = Any()

    /**
     * The client for the server and the token as they are now, or null while scrobbling is off, has
     * no token or has a login that waits. It keeps to this server and this token, so that no token
     * reaches the server of another one. It is asked for again before each request.
     */
    private fun client(): ListenBrainzClient? = synchronized(login) {
        val settings = app.settings.state.value
        val on = settings.scrobble && !app.sessions.loginHeld
        val token = if (on) app.sessions.scrobbleToken() else null
        if (token.isNullOrBlank()) return null
        val server = app.sessions.scrobbleServer ?: settings.scrobbleServer
        ListenBrainzClient(app.http, { server }, { token }, BuildConfig.VERSION_NAME)
    }

    /**
     * Keeps what the listener set. It throws when the token cannot be stored, and then nothing has
     * changed. A login that waits is theirs again when they switch it on as it is, and its listens
     * go out. With another server or token its listens are removed, so that they reach no other
     * profile.
     */
    fun save(enabled: Boolean, server: String, token: String) {
        val address = server.trim().ifBlank { Settings().scrobbleServer }
        val another: Boolean
        synchronized(login) {
            another = waitsForAnother(address, token.trim())
            // The token and its server are written in one step.
            app.sessions.setScrobbleToken(token, address)
        }
        // A login that waits sends nothing, so its listens are removed before anything goes.
        if (another) app.library.clearScrobbles()
        synchronized(login) {
            if (enabled || another) app.sessions.heldLogin = null
            app.settings.update { it.copy(scrobble = enabled, scrobbleServer = address) }
        }
    }

    /** Whether a login waits, and [server] and [token] are not that one. */
    private fun waitsForAnother(server: String, token: String): Boolean {
        val waiting = app.sessions.heldLogin ?: return false
        val before = waiting.ifEmpty {
            print(app.settings.state.value.scrobbleServer, app.sessions.scrobbleToken().orEmpty())
        }
        return before != print(server, token)
    }

    /**
     * What keeps these settings from being saved, as the text for the dialog, or null. An address
     * or a token that nothing can be sent with is not taken. Scrobbling can still be switched
     * off with both as they were, and the token can be removed.
     */
    fun refusal(enabled: Boolean, server: String, token: String): Int? {
        // Nothing is ever sent without a token, so it can be removed whatever the address says.
        val sameServer = server == app.settings.state.value.scrobbleServer
        val asBefore = token == app.sessions.scrobbleToken().orEmpty()
        if (!enabled && sameServer && (asBefore || token.isEmpty())) return null
        return when {
            !canReach(server) -> R.string.error_scrobble_address_invalid
            !ListenBrainzClient.canSend(token) -> R.string.error_scrobble_token_rejected
            else -> null
        }
    }

    /**
     * Whether a request of this app can go to [server], where a blank text is the server of
     * ListenBrainz. The app sends nothing without encryption, so an address without https gets
     * no request, unless Android allows that for its host.
     */
    private fun canReach(server: String): Boolean {
        if (server.isBlank()) return true
        val url = ScrobbleServer.address(server)?.toHttpUrlOrNull() ?: return false
        return url.isHttps ||
            NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(url.host)
    }

    /** Turns scrobbling off and forgets the login. */
    fun forget() = save(enabled = false, server = "", token = "")

    /**
     * Turns scrobbling off and lets the login and the listens that wait stay, because nobody can
     * say whose they are. [save] gives them back or removes them. [listensWait] says whether
     * there are such listens.
     */
    fun hold(listensWait: Boolean) = synchronized(login) {
        if (listensWait || app.sessions.storesScrobbleToken) {
            // A token that cannot be read at the moment is compared when it is claimed.
            val token = app.sessions.scrobbleToken()
            val server = app.settings.state.value.scrobbleServer
            app.sessions.heldLogin = token?.let { print(server, it) }.orEmpty()
        }
        app.settings.update { it.copy(scrobble = false) }
    }

    /**
     * The login is written to two files of preferences. Where the settings could not be written,
     * they are put right: a login that waits is off, and the server is the one of the token.
     * Scrobbling is off where no token is stored, such as after the keystore lost its key or after
     * a restore of an earlier version on another phone, so that the settings do not say On while
     * nothing is sent.
     */
    fun restore() {
        val settings = app.settings.state.value
        val on = settings.scrobble && !app.sessions.loginHeld && app.sessions.storesScrobbleToken
        val server = app.sessions.scrobbleServer ?: settings.scrobbleServer
        if (on == settings.scrobble && server == settings.scrobbleServer) return
        app.settings.update { it.copy(scrobble = on, scrobbleServer = server) }
    }

    /** Tells a server and token from others without keeping the token twice. */
    private fun print(server: String, token: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$server\n$token".toByteArray()).joinToString("") { "%02x".format(it) }

    /** A file without an artist tag has nothing worth sending. */
    private fun sendable(track: Track) = !(
        track.isFile && (
            track.artist.isBlank() || track.artist ==
                app.getString(R.string.import_unknown_artist)
            )
        )

    /**
     * Tells the server what the listener hears at this moment. It is no listen, nothing of it
     * counts, and nothing is kept to be sent later.
     */
    suspend fun playingNow(track: Track) {
        if (!sendable(track) || !pause.over) return
        withContext(Dispatchers.IO) {
            val client = client() ?: return@withContext
            runCatching {
                client.playingNow(track.artist, track.title, track.album, track.durationMs)
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                pause.startAfter(it)
                app.debugLog.fault(Fault.SCROBBLE_FAILED, "playing now", it, DebugLog.song(track))
            }
        }
    }

    suspend fun listened(track: Track, startedAtMs: Long) {
        if (!sendable(track)) return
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
                val client = client() ?: return@withContext false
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
     * Sends the queued listens. A listen that the server refuses for good is dropped, and a server
     * that cannot take them at the moment keeps the queue for later. The upload is left out while
     * the server wants to be left alone. The login is read again for each batch, so a listener who
     * turns scrobbling off ends an upload that runs. A failure is written down and never reaches
     * the caller.
     */
    suspend fun flush() {
        if (!pause.over) return
        lock.withLock {
            // The upload before this one can have been told to wait.
            if (!pause.over) return
            withContext(Dispatchers.IO) {
                runCatching {
                    var client: ListenBrainzClient? = null
                    ListenUpload.flush({ limit ->
                        client = client()
                        if (client == null) emptyList() else app.library.pendingScrobbles(limit)
                    }, { client?.submit(it) }, app.library::scrobblesSent) { error, dropped ->
                        pause.startAfter(error)
                        app.debugLog.fault(
                            Fault.SCROBBLE_FAILED,
                            if (dropped > 0) {
                                "a listen refused for good and removed"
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
        if (!canReach(server)) {
            throw ServiceException(
                400,
                "The server address is not valid.",
                Problem.SCROBBLE_ADDRESS_INVALID
            )
        }
        ListenBrainzClient(app.http, { server }, { token }).validate()
    }
}
