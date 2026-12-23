package io.github.yyan115.opentune

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The manifest of a stream is part of the address of its song, and the app reads it there. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongManifestTest {
    private val sources get() = ApplicationProvider.getApplicationContext<OpenTuneApp>().sources

    /** The item that the player gets for a song whose manifest has the [type]. */
    private fun item(type: String): MediaItem {
        val manifest = """<?xml version="1.0"?>
            <MPD type="$type" mediaPresentationDuration="PT30S"><Period start="PT0S"><AdaptationSet
                mimeType="audio/mp4"><Representation id="1" codecs="flac" bandwidth="1000000"
                audioSamplingRate="96000"><BaseURL>https://audio.test/song/</BaseURL>
            <SegmentTemplate timescale="1" duration="15" startNumber="1" media="seg.m4s"
                initialization="init.mp4"/></Representation></AdaptationSet></Period></MPD>"""
        return sources.item(
            Track("item", "Song", "Artist"),
            StreamInfo(
                dashManifest = manifest,
                mimeType = MimeTypes.APPLICATION_MPD,
                codec = "flac",
                quality = "LOSSLESS"
            )
        )
    }

    @Test fun theManifestIsReadFromTheAddressOfTheSong() {
        val manifest = checkNotNull(sources.manifest(item("static")))
        assertEquals(30_000L, manifest.durationMs)
        val stream = manifest.getPeriod(0).adaptationSets.single().representations.single()
        assertEquals("https://audio.test/song/", stream.baseUrls.single().url)
    }

    @Test fun aSongWithoutAFixedManifestIsLoadedByThePlayer() {
        assertNull(sources.manifest(item("dynamic")))
        assertNull(sources.manifest(MediaItem.fromUri("https://audio.test/song.m4a")))
        assertNull(sources.manifest(MediaItem.Builder().setMediaId("item").build()))
    }
}
