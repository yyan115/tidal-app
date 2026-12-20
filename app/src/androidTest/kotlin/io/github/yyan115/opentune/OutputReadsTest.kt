package io.github.yyan115.opentune

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.playback.OutputReads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player releases the track of Android under its output when a song changes, and the check for
 * an output that stands still reads that track every second. A read of a track that was just
 * released gives it as released and does not stop the app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OutputReadsTest {
    private fun track(): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(
                AudioAttributes.USAGE_MEDIA
            ).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        )
        .setAudioFormat(
            AudioFormat.Builder().setEncoding(
                AudioFormat.ENCODING_PCM_16BIT
            ).setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        )
        .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(48_000).build()

    @Test fun aTrackThatPlaysIsRead() {
        val track = track()
        try {
            assertEquals(0L, OutputReads.playedFrames(track))
            assertTrue(
                OutputReads.report(track),
                OutputReads.report(track).startsWith("0 underruns")
            )
        } finally {
            track.release()
        }
    }

    @Test fun aReleasedTrackIsReadAsReleased() {
        val track = track().also { it.release() }
        assertNull(OutputReads.playedFrames(track))
        assertNull(OutputReads.device(track))
        assertNotNull(OutputReads.report(track))
    }
}
