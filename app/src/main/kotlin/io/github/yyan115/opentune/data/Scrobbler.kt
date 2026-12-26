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
    val enabled: Boolean get() = app.settings.state.value.scrobble &&
        !app.sessions.scrobbleToken().isNullOrBlank()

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
