package io.github.yyan115.opentune.playback

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.StreamKey
import androidx.media3.common.Timeline
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.video.VideoRendererEventListener

/** A song without audio that the player can play. Another try finds the same song. */
@UnstableApi
class NoPlayableAudioException(message: String) :
    ParserException(message, null, false, C.DATA_TYPE_MEDIA)

/**
 * The sources of the songs, which refuse a song without audio that the player can play. The player
 * library takes such a song without an error: it finds no track, or no decoder for the one that it
 * finds, turns every output off and goes to the end of the song. The listener hears nothing and is
 * told nothing.
 *
 * The song is refused when it becomes the one that plays, as a file that is gone is, so the song
 * before it plays to its end. [plays] says whether a renderer of the player plays a format.
 */
@UnstableApi
class AudibleSources(
    private val sources: MediaSource.Factory,
    private val plays: (Format) -> Boolean
) : MediaSource.Factory {
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) =
        apply { sources.setDrmSessionManagerProvider(provider) }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) =
        apply { sources.setLoadErrorHandlingPolicy(policy) }

    override fun getSupportedTypes(): IntArray = sources.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        AudibleSource(sources.createMediaSource(mediaItem), plays)
}

/**
 * [source] with its periods watched. Everything else goes to [source] as it is. A wrapper of the
 * player library would keep a map, a listener and a handler of its own for every source that it
 * prepared, and those of a long queue add up.
 */
@UnstableApi
private class AudibleSource(
    private val source: MediaSource,
    private val plays: (Format) -> Boolean
) : MediaSource by source {
    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long
    ): MediaPeriod = AudiblePeriod(source.createPeriod(id, allocator, startPositionUs), plays)

    override fun releasePeriod(mediaPeriod: MediaPeriod) =
        source.releasePeriod((mediaPeriod as AudiblePeriod).song)

    // The compiler hands on what an interface of Java asks for, and not what it has a default for.
    override fun getInitialTimeline(): Timeline? = source.initialTimeline

    override fun isSingleWindow(): Boolean = source.isSingleWindow

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean =
        source.canUpdateMediaItem(mediaItem)

    override fun updateMediaItem(mediaItem: MediaItem) = source.updateMediaItem(mediaItem)

    override fun prepareSource(
        caller: MediaSource.MediaSourceCaller,
        playerId: PlayerId,
        bandwidthMeter: BandwidthMeter
    ) = source.prepareSource(caller, playerId, bandwidthMeter)
}

/**
 * Hands on everything of [song] but the news that it is ready, which a song without audio that can
 * be played never gives. The player asks a song that is not ready for its error once it is the one
 * that plays.
 */
@UnstableApi
private class AudiblePeriod(val song: MediaPeriod, private val plays: (Format) -> Boolean) :
    MediaPeriod by song,
    MediaPeriod.Callback {
    private var player: MediaPeriod.Callback? = null
    private var refusal: NoPlayableAudioException? = null

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        player = callback
        song.prepare(this, positionUs)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        val groups = song.trackGroups
        val audio = (0 until groups.length).map(groups::get).filter {
            it.type == C.TRACK_TYPE_AUDIO
        }.flatMap { group -> (0 until group.length).map(group::getFormat) }
        if (audio.any(plays)) {
            player?.onPrepared(this)
        } else {
            val found = audio.joinToString { it.sampleMimeType.orEmpty() }.ifEmpty { "no audio" }
            refusal = NoPlayableAudioException("Nothing in this song can be played: $found")
        }
    }

    override fun onContinueLoadingRequested(source: MediaPeriod) {
        player?.onContinueLoadingRequested(this)
    }

    override fun maybeThrowPrepareError() {
        refusal?.let { throw it }
        song.maybeThrowPrepareError()
    }

    // The compiler hands on what an interface of Java asks for, and not what it has a default for.
    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> =
        song.getStreamKeys(trackSelections)

    override fun setEndPositionUs(endPositionUs: Long): Long = song.setEndPositionUs(endPositionUs)

    @OptIn(ExperimentalApi::class)
    override fun setUsesStreamPrerollFlags() = song.setUsesStreamPrerollFlags()
}

/** Makes the renderers of the player and answers whether one of them plays a format. */
@UnstableApi
internal class AskedRenderers(private val factory: RenderersFactory) : RenderersFactory {
    @Volatile private var renderers = emptyArray<Renderer>()

    override fun createRenderers(
        eventHandler: Handler,
        videoRendererEventListener: VideoRendererEventListener,
        audioRendererEventListener: AudioRendererEventListener,
        textRendererOutput: TextOutput,
        metadataRendererOutput: MetadataOutput
    ): Array<Renderer> = factory.createRenderers(
        eventHandler,
        videoRendererEventListener,
        audioRendererEventListener,
        textRendererOutput,
        metadataRendererOutput
    ).also { renderers = it }

    /** Asked on the thread of the player, where the player library asks the renderers as well. */
    fun play(format: Format): Boolean = try {
        renderers.any {
            RendererCapabilities.isFormatSupported(it.capabilities.supportsFormat(format), true)
        }
    } catch (failed: ExoPlaybackException) {
        //noinspection SilentCatch: the player asks the same question next, and reports the failure as the error of the song
        true
    }
}
