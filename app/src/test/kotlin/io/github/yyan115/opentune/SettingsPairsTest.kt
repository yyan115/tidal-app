package io.github.yyan115.opentune

import android.os.Build
import io.github.yyan115.opentune.core.Normalization
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.changingAudio
import io.github.yyan115.opentune.ui.usesBitPerfect
import io.github.yyan115.opentune.ui.withBitPerfect
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.experimental.runners.Enclosed
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/**
 * The settings that cannot work together, as tables with one test for each combination.
 * Bit-perfect output sends the audio to the device as it is, so the equalizer and volume
 * normalization cannot be on with it. The download of saved tracks and the download of played
 * tracks are two ways to fill the same list, and at most one of them is on.
 */
@RunWith(Enclosed::class)
class SettingsPairsTest {
    /**
     * The version of Android, then bit-perfect output, the equalizer and volume normalization of
     * the settings. The columns are whether the app applies bit-perfect output on this version, and
     * the settings that change the audio and are on.
     */
    @RunWith(ParameterizedRobolectricTestRunner::class)
    class BitPerfectWithTheAudioEffects(private val row: String) {
        @Test fun theSettingsAreReadAsTheTableSays() {
            val (inputs, uses, changing) = row.split("|").map(String::trim)
            val (sdk, bitPerfect, equalizer, normalization) = inputs.split(", ")
            val settings = Settings(
                bitPerfect = bitPerfect == "on",
                equalizer = equalizer == "on",
                normalization = normalization
            )
            val before = Build.VERSION.SDK_INT
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk.toInt())
            try {
                assertEquals(row, uses, if (settings.usesBitPerfect()) "uses" else "ignored")
            } finally {
                ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", before)
            }
            assertEquals(
                row,
                changing,
                settings.changingAudio().joinToString("+") { it.name }.ifEmpty { "none" }
            )
            val turnedOn = settings.withBitPerfect()
            assertEquals(
                row,
                Triple(true, false, Normalization.OFF),
                Triple(
                    turnedOn.bitPerfect,
                    turnedOn.equalizer,
                    turnedOn.normalization
                )
            )
            assertEquals(
                "Nothing else changes: $row",
                settings,
                turnedOn.copy(
                    bitPerfect = settings.bitPerfect,
                    equalizer = settings.equalizer,
                    normalization = settings.normalization
                )
            )
        }

        companion object {
            @JvmStatic
            @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
            fun rows(): List<Array<Any>> = listOf(
                "33, off, off, off | ignored | none",
                "33, off, off, track | ignored | NORMALIZATION",
                "33, off, off, album | ignored | NORMALIZATION",
                "33, off, on, off | ignored | EQUALIZER",
                "33, off, on, track | ignored | EQUALIZER+NORMALIZATION",
                "33, off, on, album | ignored | EQUALIZER+NORMALIZATION",
                "33, on, off, off | ignored | none",
                "33, on, off, track | ignored | NORMALIZATION",
                "33, on, off, album | ignored | NORMALIZATION",
                "33, on, on, off | ignored | EQUALIZER",
                "33, on, on, track | ignored | EQUALIZER+NORMALIZATION",
                "33, on, on, album | ignored | EQUALIZER+NORMALIZATION",
                "34, off, off, off | ignored | none",
                "34, off, off, track | ignored | NORMALIZATION",
                "34, off, off, album | ignored | NORMALIZATION",
                "34, off, on, off | ignored | EQUALIZER",
                "34, off, on, track | ignored | EQUALIZER+NORMALIZATION",
                "34, off, on, album | ignored | EQUALIZER+NORMALIZATION",
                "34, on, off, off | uses | none",
                "34, on, off, track | uses | NORMALIZATION",
                "34, on, off, album | uses | NORMALIZATION",
                "34, on, on, off | uses | EQUALIZER",
                "34, on, on, track | uses | EQUALIZER+NORMALIZATION",
                "34, on, on, album | uses | EQUALIZER+NORMALIZATION",
                "36, off, off, off | ignored | none",
                "36, off, off, track | ignored | NORMALIZATION",
                "36, off, off, album | ignored | NORMALIZATION",
                "36, off, on, off | ignored | EQUALIZER",
                "36, off, on, track | ignored | EQUALIZER+NORMALIZATION",
                "36, off, on, album | ignored | EQUALIZER+NORMALIZATION",
                "36, on, off, off | uses | none",
                "36, on, off, track | uses | NORMALIZATION",
                "36, on, off, album | uses | NORMALIZATION",
                "36, on, on, off | uses | EQUALIZER",
                "36, on, on, track | uses | EQUALIZER+NORMALIZATION",
                "36, on, on, album | uses | EQUALIZER+NORMALIZATION"
            ).map { arrayOf<Any>(it) }
        }
    }

    /**
     * The download of saved tracks and of played tracks, each off or on, then the one that is
     * turned on or off. The column is the state after it.
     */
    @RunWith(Parameterized::class)
    class DownloadsOfSavedAndPlayedTracks(private val row: String) {
        @Test fun theSettingsEndAsTheTableSays() {
            val (inputs, after) = row.split("|").map(String::trim)
            val (saved, played, turned) = inputs.split(", ")
            val start = Settings(
                downloadSaved = saved.last() == '1',
                downloadPlayed = played.last() == '1'
            )
            val on = turned.endsWith("on")
            val end = if (turned.contains("saved")) {
                start.withDownloadSaved(on)
            } else {
                start.withDownloadPlayed(on)
            }
            val saved1 = if (end.downloadSaved) 1 else 0
            val played1 = if (end.downloadPlayed) 1 else 0
            assertEquals(row, after, "saved $saved1, played $played1")
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun rows(): List<Array<Any>> = listOf(
                "saved 0, played 0, turn saved on | saved 1, played 0",
                "saved 0, played 0, turn saved off | saved 0, played 0",
                "saved 0, played 0, turn played on | saved 0, played 1",
                "saved 0, played 0, turn played off | saved 0, played 0",
                "saved 0, played 1, turn saved on | saved 1, played 0",
                "saved 0, played 1, turn saved off | saved 0, played 1",
                "saved 0, played 1, turn played on | saved 0, played 1",
                "saved 0, played 1, turn played off | saved 0, played 0",
                "saved 1, played 0, turn saved on | saved 1, played 0",
                "saved 1, played 0, turn saved off | saved 0, played 0",
                "saved 1, played 0, turn played on | saved 0, played 1",
                "saved 1, played 0, turn played off | saved 1, played 0",
                "saved 1, played 1, turn saved on | saved 1, played 0",
                "saved 1, played 1, turn saved off | saved 0, played 1",
                "saved 1, played 1, turn played on | saved 0, played 1",
                "saved 1, played 1, turn played off | saved 1, played 0"
            ).map { arrayOf<Any>(it) }
        }
    }
}
