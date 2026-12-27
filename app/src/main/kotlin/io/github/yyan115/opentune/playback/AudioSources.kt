package io.github.yyan115.opentune.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.RangedDownload
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.ServerWaits
import io.github.yyan115.opentune.data.writeWhole
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

@UnstableApi
class AudioSources(private val app: OpenTuneApp) {
    private val qualities = ConcurrentHashMap<String, String>()
    private val gains = ConcurrentHashMap<String, Gains>()

    /** What the servers of the songs asked for, from their answers to the next try of a song. */
    val waits = ServerWaits()
    fun quality(id: String): String? = qualities[id]
    fun gains(id: String): Gains? = gains[id]

    /** Called on any thread when the gain of a track becomes known. */
    @Volatile var onGains: ((String) -> Unit)? = null

    /**
     * ReplayGain values in decibels and linear peak amplitudes, as returned by TIDAL for a track
     * and its album.
     */
    data class Gains(
        val track: Double?,
        val trackPeak: Double?,
        val album: Double?,
        val albumPeak: Double?
    )
    val cache by lazy {
        SimpleCache(
            File(app.filesDir, "offline_audio"),
            NoOpCacheEvictor(),
            StandaloneDatabaseProvider(app)
        )
    }
    private val streamingCache by lazy {
        SimpleCache(
            File(app.cacheDir, "streaming_audio"),
            LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
            StandaloneDatabaseProvider(app)
        )
    }

    /**
     * A silent connection fails after twelve seconds, so the player retries before its buffer runs
     * dry.
     */
    private val streamingHttp by lazy {
        app.http.newBuilder().connectTimeout(
            8,
            java.util.concurrent.TimeUnit.SECONDS
        ).readTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /**
     * Reads from the network or from the device. A page in the place of audio, such as the login
     * page of a network, is refused before a cache keeps it as a part of the song.
     */
    private val upstream: DataSource.Factory by lazy {
        DefaultDataSource.Factory(
            app,
            OkHttpDataSource.Factory(streamingHttp)
                .setContentTypePredicate { !RangedDownload.isPage(it) }
        )
    }
    fun dataSource(offlineOnly: Boolean = false): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache).setCacheWriteDataSinkFactory(null)
            .setUpstreamDataSourceFactory(
                if (offlineOnly) {
                    DefaultDataSource.Factory(
                        app,
                        androidx.media3.datasource.PlaceholderDataSource.FACTORY
                    )
                } else {
                    val streams = CacheDataSource.Factory().setCache(streamingCache)
                        .setUpstreamDataSourceFactory(upstream)
                    DataSource.Factory {
                        SongDataSource(upstream.createDataSource(), streams.createDataSource())
                    }
                }
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    fun downloadSource(): CacheDataSource.Factory =
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
    fun clearStreamingCache() {
        streamingCache.keys.toList().forEach(streamingCache::removeResource)
    }

    fun wifi(): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(
            manager.activeNetwork
        )?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    suspend fun resolve(track: Track): MediaItem {
        val saved = app.library.get(track.id) ?: track
        fun note(category: DebugLog.Category, text: String) =
            app.debugLog.add(category, text, DebugLog.song(saved))
        saved.localUri?.let { local ->
            if (local.startsWith("opentune-offline:")) {
                note(DebugLog.Category.AUDIO, "source: download")
                return item(saved, readOffline(saved.id))
            }
            // The file of a download is in a folder that the listener can reach. When it is gone,
            // the track is a stream again. A file whose storage is away stays a download, and the
            // track is streamed until the storage is back.
            if (!saved.isDownload || app.downloadFiles.readable(Uri.parse(local))) {
                note(
                    DebugLog.Category.AUDIO,
                    "source: ${if (saved.isDownload) "download" else "local file"}"
                )
                return metadata(saved).setUri(local).build()
            }
            if (app.downloadFiles.gone.among(listOf(saved)).isEmpty()) {
                note(DebugLog.Category.AUDIO, "download storage not available: streaming")
            } else {
                note(DebugLog.Category.AUDIO, "download file missing: streaming")
                app.library.removeLocal(saved.id)
            }
        }
        if (app.settings.state.value.offline) {
            throw ServiceException(
                0,
                "This track is not available offline. Download it first.",
                Problem.NOT_AVAILABLE_OFFLINE
            )
        }
        val settings = app.settings.state.value
        val wifi = wifi()
        val wanted = if (wifi) settings.quality else settings.mobileQuality
        val stream = app.tidal.stream(track.id, wanted)
        note(
            DebugLog.Category.TIDAL,
            "stream: asked ${DebugReport.quality(
                wanted
            )} (${if (wifi) "Wi-Fi" else "mobile"} setting), got ${stream.qualityLabel}"
        )
        return item(track, stream)
    }

    fun item(track: Track, stream: StreamInfo): MediaItem {
        qualities[track.id] = stream.qualityLabel
        gains[track.id] =
            Gains(stream.trackGain, stream.trackPeak, stream.albumGain, stream.albumPeak)
        onGains?.invoke(track.id)
        return metadata(track).setUri(stream.uri ?: manifestUri(stream))
            .setMimeType(stream.mimeType).setTag(stream.qualityLabel).build()
    }

    /**
     * Removes the segments of a download and the record of their stream. A record that cannot be
     * read does not name its segments. They go as well when no other record can need them.
     */
    fun removeOffline(id: String) {
        val record = offlineFile(id)
        val stream = app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "download record") {
            readOffline(id)
        }
        if (stream != null) {
            val item = MediaItem.Builder().setUri(
                manifestUri(stream)
            ).setMimeType(MimeTypes.APPLICATION_MPD).build()
            androidx.media3.exoplayer.dash.offline.DashDownloader.Factory(downloadSource())
                .setExecutor(java.util.concurrent.Executor { it.run() }).create(item).remove()
        }
        check(record.delete()) { "The download record could not be removed." }
        if (stream == null && record.parentFile?.list().orEmpty().none(::isRecord)) {
            cache.keys.toList().forEach(cache::removeResource)
        }
        qualities.remove(id)
    }

    /** The description of a part of a file lies beside the records and ends in another way. */
    private fun isRecord(name: String) = name.endsWith(RECORD) && !name.endsWith(".part$RECORD")

    /**
     * A queue item for [track]. [manual] marks a track that the listener added by hand, so that it
     * plays ahead of the rest of the queue.
     */
    fun unresolved(track: Track, manual: Boolean = false): MediaItem = unresolvedItem(track, manual)

    private fun metadata(track: Track, manual: Boolean = false): MediaItem.Builder =
        trackMetadata(track, manual)

    fun manifestUri(stream: StreamInfo): String =
        MANIFEST_ADDRESS + Base64.getEncoder().encodeToString(
            requireNotNull(stream.dashManifest).toByteArray(Charsets.UTF_8)
        )

    /**
     * The manifest that the address of [item] holds. Null for a song that is one file, and for a
     * manifest that changes while it plays, which the player has to load again and again.
     */
    fun manifest(item: MediaItem): DashManifest? {
        val address = item.localConfiguration?.uri ?: return null
        val encoded = address.toString()
        if (!encoded.startsWith(MANIFEST_ADDRESS)) return null
        val text = Base64.getDecoder().decode(encoded.removePrefix(MANIFEST_ADDRESS))
        return DashManifestParser().parse(address, text.inputStream()).takeUnless { it.dynamic }
    }

    fun offlineFile(id: String): File = File(app.filesDir, "downloads").apply {
        mkdirs()
    }.resolve(safeId(id) + RECORD)

    /** The description of a stream while it is written. A stop of the app can leave it, cut. */
    fun unfinishedOfflineFile(id: String): File = File(offlineFile(id).path + ".tmp")

    /**
     * Saves the description of the stream of a download. [requested] is the quality that the
     * listener asked for, so that a later try can go on.
     */
    fun saveOffline(id: String, stream: StreamInfo, requested: String? = null) {
        offlineFile(id).writeWhole(
            JSONObject().apply {
                requested?.let { put("requested", it) }
                put("uri", stream.uri)
                put("manifest", stream.dashManifest)
                put("mime", stream.mimeType)
                put("codec", stream.codec)
                put("quality", stream.quality)
                put("bitDepth", stream.bitDepth)
                put("sampleRate", stream.sampleRate)
                stream.trackGain?.let { put("trackGain", it) }
                stream.trackPeak?.let { put("trackPeak", it) }
                stream.albumGain?.let { put("albumGain", it) }
                stream.albumPeak?.let { put("albumPeak", it) }
            }.toString(),
            unfinishedOfflineFile(id)
        )
    }

    /**
     * The quality that the listener asked for when the download of [id] began, or null. A download
     * without a record of its stream has none, and neither has one whose record cannot be read.
     */
    fun requestedQuality(id: String): String? =
        offlineFile(id).takeIf { it.exists() }?.let { file ->
            app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "download record") {
                val _ = readOffline(id)
                JSONObject(file.readText()).optString("requested").ifBlank { null }
            }
        }

    fun readOffline(id: String): StreamInfo {
        val json = JSONObject(offlineFile(id).readText())
        return StreamInfo(
            json.optString("uri").takeIf { it.isNotBlank() && it != "null" },
            json.optString("manifest").takeIf { it.isNotBlank() && it != "null" },
            json.getString("mime"),
            json.getString("codec"),
            json.getString("quality"), json.optInt("bitDepth"), json.optInt("sampleRate"),
            json.optDouble("trackGain", Double.NaN).takeIf { !it.isNaN() },
            json.optDouble("trackPeak", Double.NaN).takeIf { !it.isNaN() },
            json.optDouble("albumGain", Double.NaN).takeIf { !it.isNaN() },
            json.optDouble("albumPeak", Double.NaN).takeIf { !it.isNaN() }
        )
    }

    companion object {
        /** The start of an address that holds the manifest of a stream. */
        private const val MANIFEST_ADDRESS = "data:application/dash+xml;base64,"

        /** The end of the name of a record of a stream. */
        private const val RECORD = ".json"

        fun safeId(id: String): String =
            MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
                .joinToString("") { "%02x".format(it) }.take(32)
    }
}
