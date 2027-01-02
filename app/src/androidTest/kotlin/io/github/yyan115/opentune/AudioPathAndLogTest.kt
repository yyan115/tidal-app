package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.playback.OutputDevice
import io.github.yyan115.opentune.playback.PlaybackPath
import io.github.yyan115.opentune.ui.DebugLogActions
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.DebugLogState
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SourceDetailsSheet
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The audio details of the song that plays show the path of its audio, and the debug log says what
 * happened without naming a song.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AudioPathAndLogTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val track = Track(
        "2300001",
        "A Title That The Log Must Not Hold",
        "An Artist That The Log Must Not Hold"
    )

    private fun details(path: PlaybackPath?) {
        compose.setContent {
            OpenTuneTheme("dark") {
                SourceDetailsSheet(
                    "FLAC · 24-bit · 96 kHz",
                    track,
                    null,
                    path = path,
                    highResolution = true
                ) {}
            }
        }
    }

    private fun value(tag: String) = compose.onNodeWithTag(tag)

    @Test fun aBitPerfectConnectionIsShownStepByStep() {
        details(
            PlaybackPath(
                24,
                24,
                32,
                96_000,
                true,
                OutputDevice.USB,
                "Test DAC",
                listOf(DacFormat(44_100, 16, 12), DacFormat(384_000, 32, 12))
            )
        )
        value("source-decoder").assertTextEquals("24 bit")
        value("source-output").assertTextEquals("32 bit · 96 kHz")
        value("source-android").assertTextEquals("Bit-perfect")
        value("source-device").assertTextEquals("Test DAC")
        value("source-formats").assertTextEquals("16, 32 bit · 44.1-384 kHz")
    }

    @Test fun areducedSongSaysSo() {
        details(PlaybackPath(24, 16, 16, 44_100, false, OutputDevice.SPEAKER))
        value("source-output").assertTextContains("16 bit (reduced from 24 bit)")
        value("source-android").assertTextEquals("Mixer")
        value("source-device").assertTextEquals("Phone speaker")
        compose.onAllNodesWithTag("source-formats").fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }
    }

    @Test fun aSongThatDoesNotPlayShowsNoPath() {
        details(null)
        // The sheet is there, so what is not found below is left out by it.
        value("source-codec").assertTextEquals("FLAC")
        listOf("source-decoder", "source-output", "source-android", "source-device").forEach {
            assertTrue(it, compose.onAllNodesWithTag(it).fetchSemanticsNodes().isEmpty())
        }
    }

    @Test fun theReportStartsWithTheAppThePhoneTheSettingsAndTheOutputs() {
        val header = DebugReport.header(app)
        val dacs = app.getSystemService(
            android.media.AudioManager::class.java
        ).getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            .count {
                it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE ||
                    it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
            }
        assertEquals("Six lines and one more for each USB DAC: $header", 6 + dacs, header.size)
        header.drop(6).forEach {
            assertTrue(
                it,
                it.matches(Regex("USB .*: bit-perfect: .* · mixer: .* · device reports .*"))
            )
        }
        assertTrue(header[0], header[0].startsWith("OpenTune ${BuildConfig.VERSION_NAME} · "))
        assertTrue(
            header[1],
            header[1].contains(
                "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}, build "
            )
        )
        assertTrue(
            header[2],
            header[2].startsWith("Quality ") && header[2].contains("bit-perfect ")
        )
        assertTrue(
            header[3],
            header[3].startsWith("Power: battery use ") && header[3].contains(" · Data Saver ")
        )
        assertTrue(
            header[4],
            header[4].matches(
                Regex(
                    "Storage: \\d+\\.\\d GB free · permissions: notifications (allowed|blocked), app links .*, \\d+ music folders"
                )
            )
        )
        assertTrue(
            header[5],
            header[5].startsWith("Outputs: ") && header[5].contains("phone speaker")
        )
        val text = DebugReport.text(DebugReport.lines(header, emptyList(), names = false))
        assertTrue(text, text.startsWith("OpenTune debug log\nOpenTune "))
    }

    /**
     * The log as the page holds it once it has read it. It is read before the page is drawn,
     * because the clock of a test can go on, after work in the background, on that background
     * thread, and a list cannot be drawn there.
     */
    private fun loaded() = DebugLogState().also {
        it.header = DebugReport.header(app)
        it.entries = app.debugLog.entries()
    }

    /**
     * Songs of earlier in the day, enough to fill any screen. Their lines grow once the names are
     * included, and the newest line has to stay on the screen through that.
     */
    private fun playedEarlier() = repeat(60) {
        val earlier = Track(
            "231$it",
            "A Song Of Earlier In The Day With A Title That Is Longer Than One Line Of The Log $it",
            "An Artist Whose Name Is Long As Well"
        )
        app.debugLog.add(DebugLog.Category.PLAYER, "now playing: chosen", DebugLog.song(earlier))
    }

    @Test fun thePageLeavesSongNamesOutUntilTheListenerIncludesThem() {
        app.library.save(track)
        playedEarlier()
        app.debugLog.add(DebugLog.Category.PLAYER, "now playing: chosen", DebugLog.song(track))
        val state = loaded()
        compose.setContent {
            OpenTuneTheme("light") {
                Column {
                    Row { DebugLogActions(state) }
                    DebugLogContent(state)
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(
                " PLAYER song #",
                substring = true
            ).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "The page opens at the newest line",
            compose.onAllNodesWithText(
                "Must Not Hold",
                substring = true
            ).fetchSemanticsNodes().isEmpty()
        )
        assertFalse(DebugReport.text(state.lines!!).contains("Must Not Hold"))
        compose.onNodeWithText("Include song names").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(
                "Must Not Hold",
                substring = true
            ).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            DebugReport.text(state.lines!!).contains(
                "\"A Title That The Log Must Not Hold\" by An Artist That The Log Must Not Hold"
            )
        )
        compose.onNodeWithContentDescription("Save").assertIsEnabled()
        compose.onNodeWithContentDescription("Share").assertIsEnabled()
        // The file that Share hands on can be read through the address that another app gets.
        val file = File(app.cacheDir, "debug").apply {
            mkdirs()
        }.resolve("opentune-log-test.txt").also { it.writeText("shared text") }
        val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
        assertEquals(
            "shared text",
            app.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        )
        file.delete()
    }

    @Test fun aLongLogOpensAtItsEnd() {
        repeat(3_000) { app.debugLog.add(DebugLog.Category.APP, "filler line $it") }
        app.debugLog.add(DebugLog.Category.APP, "the newest line of the log")
        val state = loaded()
        compose.setContent { OpenTuneTheme("light") { DebugLogContent(state) } }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText(
                "the newest line of the log",
                substring = true
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("debug-log-text").performScrollToIndex(0)
        compose.onNodeWithText(
            "OpenTune ${BuildConfig.VERSION_NAME}",
            substring = true
        ).assertIsDisplayed()
    }
}
