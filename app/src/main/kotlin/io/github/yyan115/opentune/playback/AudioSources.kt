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
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.RangedDownload
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.ServerWaits
import io.github.yyan115.opentune.data.stored
import io.github.yyan115.opentune.data.writeWhole
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import org.json.JSONObject

@UnstableApi
class AudioSources(private val app: OpenTuneApp) {
    private val qualities = OfTheLastSongs<String>()

    /** What was asked of TIDAL for the songs that have an address from it now. */
    private val asked = OfTheLastSongs<Asked>()

    /** The songs whose record names a file, and that are streamed because it is away or gone. */
    private val inPlaceOfAFile: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun streamsInPlaceOfItsFile(id: String) = id in inPlaceOfAFile
    private val gains = OfTheLastSongs<Gains>()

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
    private val records = StreamRecords({ File(app.cacheDir, "stream_records") })
    internal val streamingCache by lazy {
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

    /**
     * The source of the data of a song. Without the network it reads the downloads, the files of
     * the device and, for a [streamed] song, the cache of the streams.
     */
    fun dataSource(
        offlineOnly: Boolean = false,
        streamed: Boolean = false
    ): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(cache).setCacheWriteDataSinkFactory(null)
        .setUpstreamDataSourceFactory(
            if (offlineOnly) {
                val device = DefaultDataSource.Factory(
                    app,
                    androidx.media3.datasource.PlaceholderDataSource.FACTORY
                )
                if (streamed) streamsOver(device) else device
            } else {
                val streams = streamsOver(upstream)
                DataSource.Factory {
                    SongDataSource(upstream.createDataSource(), streams.createDataSource())
                }
            }
        )
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** The cache of the streams, which reads from [source] what it does not hold. */
    private fun streamsOver(source: DataSource.Factory): CacheDataSource.Factory =
        CacheDataSource.Factory().setCache(streamingCache).setUpstreamDataSourceFactory(source)
            // The stream plays without the cache once the storage takes no more.
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    fun downloadSource(): CacheDataSource.Factory =
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)

    /** Forgets what TIDAL said about the songs that are not among the ones [onDevice]. */
    fun forget(onDevice: Set<String>) {
        qualities.keepOnly(onDevice)
        asked.keepOnly(onDevice)
        gains.keepOnly(onDevice)
    }

    fun clearStreamingCache() {
        streamingCache.keys.toList().forEach(streamingCache::removeResource)
        records.clear()
    }

    /**
     * Whether Android takes the network for one that costs no data, which a download that waits for
     * Wi-Fi asks of it as well. A hotspot of a phone is Wi-Fi that costs data, and a network cable
     * is none that costs none.
     */
    fun wifi(): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        return manager.capabilitiesOf(
            manager.activeNetwork
        )?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    /** The quality that a stream is asked for on the network of now. */
    fun streamingQuality(): AudioQuality = qualityFor(streamsCostNothing())

    private fun qualityFor(free: Boolean): AudioQuality = app.settings.state.value.let {
        if (free) it.quality else it.mobileQuality
    }

    private fun streamsCostNothing(): Boolean =
        app.getSystemService(ConnectivityManager::class.java).readsForFree()

    /** The songs whose address is of another quality than [quality] and was not brought to it. */
    fun askedOtherThan(quality: AudioQuality): Set<String> =
        asked.where { it.quality != quality && it.settledFor != quality }

    /**
     * Says that the player takes the addresses of the songs [ids] for [quality] and asks for each
     * again when it gets it ready. A song of [stay] has a place where it keeps its address for now.
     */
    fun takeAddresses(ids: Set<String>, stay: Set<String>, quality: AudioQuality) =
        asked.change(ids) { id, was ->
            was.copy(taken = true, settledFor = if (id in stay) was.settledFor else quality)
        }

    /**
     * The item of [track] with the address of its audio. With [mayReuse], a stream whose record was
     * kept and whose whole audio is in the cache of the streams needs no request, also without a
     * network or in offline mode. A stream that is in the cache in part is asked for, and plays
     * from that part when the request gives no answer.
     */
    suspend fun resolve(track: Track, mayReuse: Boolean = false): MediaItem {
        val saved = app.stored(track)
        val before = asked[track.id]
        // A file and a stream from the cache cost no data, whatever quality they were asked in.
        asked.remove(track.id)
        inPlaceOfAFile.remove(track.id)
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
        if (track.localUri != null) inPlaceOfAFile.add(track.id)
        val taken = before?.takeIf { it.taken }
        if (taken != null && !app.settings.state.value.offline) {
            return askedAnew(track, saved, taken)
        }
        // Offline mode asks for nothing, so a song whose address was taken plays from the phone.
        if (!mayReuse && taken == null) return requested(track, saved)
        return wholeInCache(track, saved) ?: requestedOrBegun(track, saved)
    }

    /** The item of [track] from its record, when the cache of the streams holds all its audio. */
    private fun wholeInCache(track: Track, saved: Track): MediaItem? =
        fromCache(track) { files -> files.all(streamingCache::holds) }?.also {
            app.debugLog.add(
                DebugLog.Category.AUDIO,
                "source: cache of the streams",
                DebugLog.song(saved)
            )
        }

    /**
     * A song whose address the player has taken away for another quality. It gets the stream of
     * [before] again without a request when it is whole on the phone and data costs money, or when
     * that stream has the wanted quality, and it keeps the stream when no new address comes.
     */
    private suspend fun askedAnew(track: Track, saved: Track, before: Asked): MediaItem {
        val wanted = streamingQuality()
        val stays = Asked(before.quality, settledFor = wanted)
        if (before.quality == wanted || !streamsCostNothing()) {
            wholeInCache(track, saved)?.let {
                asked[track.id] = stays
                return it
            }
        }
        return try {
            requested(track, saved)
        } catch (error: CancellationException) {
            asked[track.id] = before
            throw error
        } catch (error: Exception) {
            val had = fromCache(track) { true } ?: throw error
            val song = DebugLog.song(saved)
            app.debugLog.fault(Fault.LOAD_FAILED, "stream", error, song)
            app.debugLog.add(DebugLog.Category.AUDIO, "source: the address that it had", song)
            asked[track.id] = stays
            had
        }
    }

    /**
     * The item of a stream as TIDAL answers it now. When no answer comes, because of the network,
     * offline mode or TIDAL itself, a stream of which the cache holds a part plays from its record,
     * as far as that part goes.
     */
    private suspend fun requestedOrBegun(track: Track, saved: Track): MediaItem = try {
        requested(track, saved)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val begun = fromCache(track) { files ->
            files.any { streamingCache.getCachedSpans(it).isNotEmpty() }
        } ?: throw error
        val song = DebugLog.song(saved)
        if (!app.settings.state.value.offline) {
            app.debugLog.fault(Fault.LOAD_FAILED, "stream", error, song)
        }
        app.debugLog.add(DebugLog.Category.AUDIO, "source: cache of the streams", song)
        begun
    }

    private suspend fun requested(track: Track, saved: Track): MediaItem {
        fun note(category: DebugLog.Category, text: String) =
            app.debugLog.add(category, text, DebugLog.song(saved))
        if (app.settings.state.value.offline) {
            throw ServiceException(
                0,
                "This track is not available offline. Download it first.",
                Problem.NOT_AVAILABLE_OFFLINE
            )
        }
        val free = streamsCostNothing()
        val wanted = qualityFor(free)
        val stream = app.tidal.stream(track.id, wanted)
        note(
            DebugLog.Category.TIDAL,
            "stream: asked ${DebugReport.quality(
                wanted
            )} (${if (free) "Wi-Fi" else "mobile"} setting), got ${stream.qualityLabel}"
        )
        val found = item(track, stream)
        // The record holds the address for the case that the song is asked for again in vain.
        keepStream(found)
        asked[track.id] = Asked(wanted)
        return found
    }

    fun item(track: Track, stream: StreamInfo): MediaItem = item(
        track,
        StreamRecord(
            stream.uri ?: manifestUri(stream),
            stream.mimeType,
            stream.qualityLabel,
            Gains(stream.trackGain, stream.trackPeak, stream.albumGain, stream.albumPeak)
        )
    )

    private fun item(track: Track, stream: StreamRecord): MediaItem {
        stream.quality?.let { qualities[track.id] = it }
        stream.gains?.let { gains[track.id] = it }
        onGains?.invoke(track.id)
        return metadata(track).setUri(stream.address)
            .setMimeType(stream.mimeType).setTag(stream.quality).build()
    }

    /**
     * Writes the record of the stream of [item], from which the song can play again without an
     * answer of TIDAL. A record that cannot be written costs one request later.
     */
    fun keepStream(item: MediaItem) {
        val stream = item.localConfiguration ?: return
        val _ = app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "stream record") {
            records.keep(
                item.mediaId,
                StreamRecord(
                    stream.uri.toString(),
                    stream.mimeType,
                    stream.tag as? String,
                    gains(item.mediaId)
                )
            )
        }
    }

    /** The item of [track] from its record, when the files of its stream are [enough]. */
    private fun fromCache(track: Track, enough: (files: List<String>) -> Boolean): MediaItem? =
        app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "stream record") {
            records.find(track.id)?.takeIf { stream ->
                val manifest = manifestAt(Uri.parse(stream.address))
                val files =
                    if (manifest != null) manifest.fileAddresses() else listOf(stream.address)
                files != null && enough(files)
            }?.let { item(track, it) }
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
     * plays ahead of the rest of the queue. [similar] marks one that Autoplay added.
     */
    fun unresolved(track: Track, manual: Boolean = false, similar: Boolean = false): MediaItem =
        unresolvedItem(track, manual, similar = similar)

    private fun metadata(track: Track, manual: Boolean = false): MediaItem.Builder =
        trackMetadata(track, manual)

    fun manifestUri(stream: StreamInfo): String =
        manifestAddress(requireNotNull(stream.dashManifest))

    /**
     * The manifest that the address of [item] holds. Null for a song that is one file, and for a
     * manifest that changes while it plays, which the player has to load again and again.
     */
    fun manifest(item: MediaItem): DashManifest? = item.localConfiguration?.uri?.let(::manifestAt)

    private fun manifestAt(address: Uri): DashManifest? {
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
        /** The end of the name of a record of a stream. */
        private const val RECORD = ".json"

        fun safeId(id: String): String =
            MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
                .joinToString("") { "%02x".format(it) }.take(32)
    }
}

/**
 * The quality that was asked for a song. [settledFor] is the quality that the song was last
 * brought to, which is another one when it kept its address. [taken] says that the player has had
 * the address taken from it.
 */
private data class Asked(
    val quality: AudioQuality,
    val settledFor: AudioQuality = quality,
    val taken: Boolean = false
)

/**
 * What the app knows of the streams of the songs that were used last, by the id of the song. A day
 * of play names thousands of songs, and the sources of the player read this of the ones that they
 * keep, which are far fewer than [LAST]. Every thread may call it.
 */
private class OfTheLastSongs<V : Any> {
    private val values = object : LinkedHashMap<String, V>(LAST, 1f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>) = size > LAST
    }

    @Synchronized operator fun get(id: String): V? = values[id]

    /** The songs whose value passes [test]. */
    @Synchronized fun where(test: (V) -> Boolean): Set<String> =
        values.entries.filter { test(it.value) }.mapTo(mutableSetOf()) { it.key }

    /** Gives each of the songs [ids] that has a value the one that [to] makes of it. */
    @Synchronized fun change(ids: Set<String>, to: (id: String, was: V) -> V) {
        for (entry in values.entries) {
            if (entry.key in ids) entry.setValue(to(entry.key, entry.value))
        }
    }

    @Synchronized operator fun set(id: String, value: V) {
        values[id] = value
    }

    @Synchronized fun remove(id: String) {
        val _ = values.remove(id)
    }

    /** Forgets every song that is not among [ids]. */
    @Synchronized fun keepOnly(ids: Set<String>) {
        val _ = values.keys.retainAll(ids)
    }

    private companion object {
        const val LAST = 100
    }
}
