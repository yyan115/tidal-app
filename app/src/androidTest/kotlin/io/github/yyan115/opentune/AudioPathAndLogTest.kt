package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.DacFormat
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.playback.OutputDevice
import io.github.yyan115.opentune.playback.PlaybackPath
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SourceDetailsSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The audio details of the song that plays show the path of its audio, and the debug log says what happened without naming a song. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AudioPathAndLogTest {
    @get:Rule(order = -2) val cleanup = LibraryCleanup()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val track = Track("2300001", "A Title That The Log Must Not Hold", "An Artist That The Log Must Not Hold")

    private fun details(path: PlaybackPath?) {
        compose.setContent { OpenTuneTheme("dark") { SourceDetailsSheet("FLAC · 24-bit · 96 kHz", track, null, path = path) {} } }
    }

    private fun value(tag: String) = compose.onNodeWithTag(tag)

    @Test fun aBitPerfectConnectionIsShownStepByStep() {
        details(PlaybackPath(24, 24, 32, 96_000, true, OutputDevice.USB, "Test DAC", listOf(DacFormat(44_100, 16, 12), DacFormat(384_000, 32, 12))))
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
        compose.onAllNodesWithTag("source-formats").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun aSongThatDoesNotPlayShowsNoPath() {
        details(null)
        listOf("source-decoder", "source-output", "source-android", "source-device").forEach { assertTrue(it, compose.onAllNodesWithTag(it).fetchSemanticsNodes().isEmpty()) }
    }

    @Test fun theLogHasItsSectionsAndNamesNoSong() {
        app.library.save(track)
        app.debugLog.playback("FLAC 24 bit 96 kHz, TIDAL, sent as 24 bit, mixer, speaker")
        app.debugLog.error("Playback error ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", java.io.IOException("timeout"))
        val report = DebugReport.build(app)
        val order = listOf("OpenTune debug log", "App ", "Phone ", "Audio settings ", "Audio devices ", "Playback ", "Errors ").map(report::indexOf)
        assertTrue("The sections are all there, in order: $order", order.all { it >= 0 } && order == order.sorted())
        assertTrue(report.contains("Phone speaker"))
        assertTrue(report.contains("sent as 24 bit"))
        assertTrue(report.contains("java.io.IOException (timeout)"))
        assertFalse(report.contains("Must Not Hold"))
    }

    @Test fun theLogPageShowsTheTextAndCanHandItOn() {
        val sections = mutableStateOf(listOf(DebugReport.Section("App", listOf("test version")), DebugReport.Section("Errors", listOf("none"))))
        compose.setContent { OpenTuneTheme("light") { DebugLogContent(sections.value) } }
        listOf("App", "test version", "Errors", "none").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        assertEquals("OpenTune debug log\nApp             test version\nErrors          none\n", DebugReport.text(sections.value))
        compose.onNodeWithText("Save").assertIsEnabled()
        compose.onNodeWithText("Share").assertIsEnabled()
        // The file that Share hands on can be read through the address that another app gets.
        val file = File(app.cacheDir, "debug").apply { mkdirs() }.resolve("opentune-log-test.txt").also { it.writeText("shared text") }
        val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
        assertEquals("shared text", app.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
        file.delete()
    }
}
