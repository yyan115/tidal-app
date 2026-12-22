package io.github.yyan115.opentune.playback

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Resolve signed stream URLs when a queue item is prepared, rather than for the whole queue. */
@UnstableApi
class ResolvingSource(
    private val app: OpenTuneApp,
    private val original: MediaItem,
    private val drmProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider? = null,
    private val loadPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy? = null
) : CompositeMediaSource<Unit>() {
    private var child: MediaSource? = null
    private var failure: IOException? = null
    private var scope: CoroutineScope? = null
    override fun getMediaItem(): MediaItem = original

    private companion object {
        const val LOAD_RETRIES = 8
    }

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val handler = Handler(android.os.Looper.myLooper()!!)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { owner ->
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
                    // The listener's marks on the queue item, such as a track added by hand, stay
                    // on the item that the player holds once it is resolved. So does its record of
                    // the song, so that the queue reads the same before and after.
                    val resolved = app.sources.resolve(track).buildUpon().apply {
                        original.mediaMetadata.extras?.let { extras ->
                            setMediaMetadata(
                                build().mediaMetadata.buildUpon().setExtras(extras).build()
                            )
                        }
                        encoded?.let(::setSongRecord)
                    }.build()
                    val offlineCopy =
                        app.library.get(track.id)?.localUri?.startsWith("opentune-offline:") == true
                    val manifest = app.sources.manifest(resolved)
                    handler.post {
                        if (scope === owner) {
                            val source = sourceOf(
                                resolved,
                                manifest,
                                app.settings.state.value.offline || offlineCopy ||
                                    track.localUri?.startsWith("opentune-offline:") == true
                            )
                            // Preparation may immediately publish a timeline and request a period.
                            child = source
                            prepareChildSource(Unit, source)
                        }
                    }
                } catch (error: Exception) {
                    //noinspection SilentCatch: the failure is passed on to the player by maybeThrowSourceInfoRefreshError, which writes it to the log
                    handler.post {
                        if (scope === owner) {
                            failure = IOException(
                                error.message ?: "The audio could not be loaded.",
                                error
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * The source of the resolved song. The manifest of a stream is part of the answer of TIDAL, so
     * the source gets it as it is. A source that loads its manifest itself keeps the thread and the
     * buffer that it loaded it with until the song leaves the queue, and every song that was played
     * would then hold a thread.
     */
    private fun sourceOf(
        resolved: MediaItem,
        manifest: DashManifest?,
        offlineOnly: Boolean
    ): MediaSource {
        val data = app.sources.dataSource(offlineOnly)
        val policy = loadPolicy ?: DefaultLoadErrorHandlingPolicy(LOAD_RETRIES)
        if (manifest != null) {
            val factory = DashMediaSource.Factory(data).setLoadErrorHandlingPolicy(policy)
            drmProvider?.let(factory::setDrmSessionManagerProvider)
            return factory.createMediaSource(manifest, resolved)
        }
        val factory = DefaultMediaSourceFactory(data).setLoadErrorHandlingPolicy(policy)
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
    ) = refreshSourceInfo(timeline)
    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long
    ): MediaPeriod = checkNotNull(child).createPeriod(id, allocator, startPositionUs)
    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        child?.releasePeriod(mediaPeriod)
    }
    override fun releaseSourceInternal() {
        scope?.cancel()
        scope = null
        super.releaseSourceInternal()
        child = null
        failure = null
    }
}

@UnstableApi
class OpenTuneSourceFactory(private val app: OpenTuneApp) : MediaSource.Factory {
    private var drmProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider? = null
    private var loadPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy? = null
    override fun setDrmSessionManagerProvider(
        provider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider
    ): MediaSource.Factory = apply { drmProvider = provider }
    override fun setLoadErrorHandlingPolicy(
        policy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
    ): MediaSource.Factory = apply { loadPolicy = policy }
    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        ResolvingSource(app, mediaItem, drmProvider, loadPolicy)
    override fun getSupportedTypes(): IntArray =
        intArrayOf(C.CONTENT_TYPE_OTHER, C.CONTENT_TYPE_DASH)
}
