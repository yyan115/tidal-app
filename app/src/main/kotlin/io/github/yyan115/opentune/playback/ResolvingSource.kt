package io.github.yyan115.opentune.playback

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.StreamKey
import androidx.media3.common.Timeline
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MaskingMediaPeriod
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.libraryGuard
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Resolve signed stream URLs when a queue item is prepared, rather than for the whole queue.
 *
 * The player keeps this source until its song leaves the queue. What the source holds of a song
 * that has played goes down with time, see [PlayedSources].
 */
@UnstableApi
class ResolvingSource(
    private val app: OpenTuneApp,
    private val original: MediaItem,
    private val played: PlayedSources,
    private val drmProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider? = null,
    private val loadPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy? = null
) : CompositeMediaSource<Unit>(),
    PlayedSource {
    /** The item of a stream as the app resolved it, from which its source is made. */
    private class Address(
        val item: MediaItem,
        val offlineOnly: Boolean,
        val streamed: Boolean,
        val song: DebugLog.Song
    )

    /**
     * The record of the stream of this song, which [forget] writes. It is only there once the
     * player has forgotten the address of the song.
     */
    private var record: Job? = null

    private var child: MediaSource? = null
    private var address: Address? = null

    /** The item that the player holds for the song, the same object for as long as it is equal. */
    private var shown: MediaItem? = null

    /** The name of the period that the player knows the song by, from its first timeline. */
    private var periodName: Any? = null

    /** The name that the source of now gives its period. */
    private var childName: Any? = null

    /** The periods that the player reads. */
    private var periods = 0

    /** The periods that wait until the song is resolved again. */
    private val waiting = mutableListOf<MaskingMediaPeriod>()
    private var resolving = false
    private var failure: IOException? = null
    private var scope: CoroutineScope? = null
    private var handler: Handler? = null
    override fun getMediaItem(): MediaItem = original

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        handler = Handler(android.os.Looper.myLooper()!!)
        scope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + libraryGuard({ app.debugLog })
        )
        resolve()
    }

    private fun resolve() {
        val owner = scope ?: return
        val back = handler ?: return
        if (resolving) return
        resolving = true
        val written = record
        owner.launch {
            try {
                val encoded = original.songRecord
                val track = encoded?.let { JsonCodec.decodeTrack(JSONObject(it)) }
                    ?: app.library.get(original.mediaId)
                    ?: throw ServiceException(
                        0,
                        "This track is no longer in the library.",
                        Problem.TRACK_MISSING
                    )
                written?.join()
                // The listener's marks on the queue item, such as a track added by hand, stay on
                // the item that the player holds once it is resolved. So does its record of the
                // song, so that the queue reads the same before and after.
                val resolved = app.sources.resolve(track, written != null).buildUpon().apply {
                    original.mediaMetadata.extras?.let { extras ->
                        setMediaMetadata(
                            build().mediaMetadata.buildUpon().setExtras(extras).build()
                        )
                    }
                    if (encoded != null) setSongRecord(encoded)
                }.build()
                // The copy of the queue can name a download that was removed or written anew.
                val stored = app.library.get(track.id) ?: track
                val download = stored.localUri?.startsWith("opentune-offline:") == true
                val streamed = !download && !SongDataSource.isFile(resolved)
                val manifest = app.sources.manifest(resolved)
                back.post {
                    if (scope === owner) {
                        resolving = false
                        val offlineOnly = app.settings.state.value.offline || download
                        // Preparation may immediately publish a timeline and request a period.
                        val found =
                            Address(resolved, offlineOnly, streamed, DebugLog.song(track))
                        val source = start(found, manifest)
                        waiting.forEach {
                            it.setMediaSource(source)
                            it.createPeriod(own(it.id))
                        }
                        waiting.clear()
                    }
                }
            } catch (error: Exception) {
                //noinspection SilentCatch: the failure is passed on to the player by maybeThrowSourceInfoRefreshError, which writes it to the log
                app.sources.waits.heard(error)
                back.post {
                    if (scope === owner) {
                        resolving = false
                        failure = IOException(
                            error.message ?: "The audio could not be loaded.",
                            error
                        )
                    }
                }
            }
        }
    }

    /** The source of a song that let its source go, made from the address that was kept. */
    private fun again(from: Address): MediaSource {
        app.debugLog.add(DebugLog.Category.AUDIO, "source: made again from its address", from.song)
        return start(from, app.sources.manifest(from.item))
    }

    private fun start(from: Address, manifest: DashManifest?): MediaSource {
        address = from
        val source = sourceOf(from, manifest)
        child = source
        prepareChildSource(Unit, source)
        return source
    }

    /**
     * The source of the resolved song. The manifest of a stream is part of the answer of TIDAL, so
     * the source gets it as it is. A source that loads its manifest itself keeps the thread and the
     * buffer that it loaded it with until the song leaves the queue, and every song that was played
     * would then hold a thread.
     */
    private fun sourceOf(from: Address, manifest: DashManifest?): MediaSource {
        val resolved = from.item
        val data = app.sources.dataSource(from.offlineOnly, from.streamed)
        val policy = loadPolicy ?: SongLoadPolicy(app.sources.waits)
        if (manifest != null) {
            val factory = DashMediaSource.Factory(data).setLoadErrorHandlingPolicy(policy)
            drmProvider?.let(factory::setDrmSessionManagerProvider)
            return factory.createMediaSource(manifest, resolved)
        }
        val factory = DefaultMediaSourceFactory(data, SongExtractors(app))
            .setLoadErrorHandlingPolicy(policy)
        drmProvider?.let(factory::setDrmSessionManagerProvider)
        return factory.createMediaSource(resolved)
    }

    override fun maybeThrowSourceInfoRefreshError() {
        failure?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(
        id: Unit,
        mediaSource: MediaSource,
        timeline: Timeline
    ) {
        childName = timeline.getUidOfPeriod(0)
        val first = periodName == null
        val name = periodName ?: childName.also { periodName = it }
        val window = timeline.getWindow(0, Timeline.Window())
        // A source of a file that is made again says at first that it knows neither the length nor
        // the place. The player has both from the source before it.
        if (first || !window.isPlaceholder) {
            refreshSourceInfo(ShapeTimeline(timeline, held(window.mediaItem), checkNotNull(name)))
        }
        // A song that was skipped before it was resolved has its source only now.
        if (periods == 0) played.idle(this)
        played.trim()
    }

    /**
     * The [item] of the song as the player holds it for as long as the song is in the queue. It
     * shares what it can with the item of the queue, and an address that holds the manifest itself
     * gives way to the address of the queue.
     */
    private fun held(item: MediaItem): MediaItem {
        val queued = original.localConfiguration?.uri
        val manifest = item.localConfiguration?.uri?.scheme == "data"
        val fresh = item.buildUpon().apply {
            if (original.songRecord != null) setRequestMetadata(original.requestMetadata)
            if (item.mediaMetadata == original.mediaMetadata) {
                setMediaMetadata(original.mediaMetadata)
            }
            if (manifest && queued != null) setUri(queued)
        }.build()
        // A source that is made again would give the player another object for the same song.
        return shown?.takeIf { it == fresh } ?: fresh.also { shown = it }
    }

    /** [id] with the name that the source of now gives its period. */
    private fun own(id: MediaSource.MediaPeriodId): MediaSource.MediaPeriodId =
        childName?.let(id::copyWithPeriodUid) ?: id

    // A song that let its source go gets it again from its address at once. A song that forgot its
    // address is resolved again while the player waits: from the record of its stream when all of
    // it is in the cache, and else as for a song that it never saw.
    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long
    ): MediaPeriod {
        played.remove(this)
        periods++
        val source = child ?: address?.let(::again)
        if (source != null) return source.createPeriod(own(id), allocator, startPositionUs)
        val later = MaskingMediaPeriod(id, allocator, startPositionUs)
        waiting.add(later)
        failure = null
        resolve()
        return LaterPeriod(later) { failure }
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        if (mediaPeriod is LaterPeriod) {
            val _ = waiting.remove(mediaPeriod.period)
            mediaPeriod.period.releasePeriod()
        } else {
            child?.releasePeriod(mediaPeriod)
        }
        periods--
        if (periods == 0) played.idle(this)
    }

    override fun letGo() {
        if (child == null) return
        releaseChildSource(Unit)
        child = null
    }

    override fun forget() {
        val known = address ?: return
        address = null
        if (known.streamed) record = scope?.launch { app.sources.keepStream(known.item) }
    }

    override fun releaseSourceInternal() {
        scope?.cancel()
        scope = null
        handler = null
        super.releaseSourceInternal()
        played.remove(this)
        child = null
        address = null
        record = null
        periodName = null
        childName = null
        periods = 0
        waiting.clear()
        resolving = false
        failure = null
    }
}

/**
 * The period of a song whose address the player has forgotten. It waits for the song as the player
 * waits for one that it never saw, and [failed] says why the song cannot be resolved.
 */
@UnstableApi
private class LaterPeriod(val period: MaskingMediaPeriod, private val failed: () -> IOException?) :
    MediaPeriod by period {
    override fun maybeThrowPrepareError() {
        failed()?.let { throw it }
        period.maybeThrowPrepareError()
    }

    // The compiler hands on what an interface of Java asks for, and not what it has a default for.
    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> =
        period.getStreamKeys(trackSelections)

    override fun setEndPositionUs(endPositionUs: Long): Long =
        period.setEndPositionUs(endPositionUs)

    @OptIn(ExperimentalApi::class)
    override fun setUsesStreamPrerollFlags() = period.setUsesStreamPrerollFlags()
}

@UnstableApi
class OpenTuneSourceFactory(private val app: OpenTuneApp) : MediaSource.Factory {
    private val played = PlayedSources()
    private var drmProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider? = null
    private var loadPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy? = null
    override fun setDrmSessionManagerProvider(
        provider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider
    ): MediaSource.Factory = apply { drmProvider = provider }
    override fun setLoadErrorHandlingPolicy(
        policy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
    ): MediaSource.Factory = apply { loadPolicy = policy }
    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        ResolvingSource(app, mediaItem, played, drmProvider, loadPolicy)
    override fun getSupportedTypes(): IntArray =
        intArrayOf(C.CONTENT_TYPE_OTHER, C.CONTENT_TYPE_DASH)
}
