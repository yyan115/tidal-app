package io.github.yyan115.opentune

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.playback.OutputReads
import org.junit.Assert.assertEquals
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
    private fun track(mode: Int = AudioTrack.MODE_STREAM, bytes: Int = 48_000): AudioTrack =
        AudioTrack.Builder()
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
            .setTransferMode(mode).setBufferSizeInBytes(bytes).build()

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
        // A track that holds its sound and repeats it plays on by itself and cannot run dry.
        val frames = 12_000
        val playing = track(AudioTrack.MODE_STATIC, frames * FRAME_BYTES)
        try {
            val sound = ByteArray(frames * FRAME_BYTES)
            assertEquals(sound.size, playing.write(sound, 0, sound.size))
            assertEquals(AudioTrack.SUCCESS, playing.setLoopPoints(0, frames, -1))
            playing.play()
            val end = SystemClock.uptimeMillis() + 20_000
            while ((OutputReads.playedFrames(playing) ?: 0) == 0L &&
                SystemClock.uptimeMillis() < end
            ) {
                Thread.sleep(20)
            }
            val report = OutputReads.report(playing)
            assertTrue(report, (OutputReads.playedFrames(playing) ?: 0) > 0)
            assertTrue(report, report.startsWith("0 underruns"))
        } finally {
            playing.release()
        }
    }

    @Test fun aReleasedTrackIsReadAsReleased() {
        val track = track().also { it.release() }
        assertNull(OutputReads.playedFrames(track))
        assertNull(OutputReads.device(track))
        assertEquals("track released", OutputReads.report(track))
    }

    private companion object {
        /** One sample of 16 bits for each of the two channels. */
        const val FRAME_BYTES = 4
    }
}
