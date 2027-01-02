package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules for the tests on a device that play sound. */
class DeviceTestSoundRulesTest {
    private val tests = File("src/androidTest/kotlin/io/github/yyan115/opentune")
        .walkTopDown().filter { it.extension == "kt" }.toList()
        .associate { it.name to SourceText.code(it.readText()) }

    /**
     * Android 10 to 15 end the system process when a volume is changed again before they told of
     * the change before, so a test that changes a volume waits for that word.
     */
    @Test fun aTestThatChangesAVolumeWaitsUntilAndroidTellsOfTheChange() {
        val changes = Regex("""\b(setStreamVolume|adjustVolume|adjustStreamVolume)\(""")
        val changing = tests.filterValues { changes.containsMatchIn(it) }
        assertTrue("No test changes a volume", changing.isNotEmpty())
        assertEquals(
            "These change a volume and listen to no android.media.VOLUME_CHANGED_ACTION",
            emptyList<String>(),
            changing.filterValues { "android.media.VOLUME_CHANGED_ACTION" !in it }.keys.toList()
        )
    }

    /**
     * A tap on the seek bar at the place of the player moves nothing and opens no output, so a
     * test that looks at the outputs taps only through the function that waits for another place.
     */
    @Test fun aTestThatLooksAtTheOutputsTapsTheSeekBarOnlyThroughTheWait() {
        val outside = tests.filterValues { "outputs" in it && "\"seek-track\"" in it }
            .filterValues { code ->
                val tap = SourceText.find(code, "private fun tapOnTheSeekBar", withBlock = true)
                "\"seek-track\"" in tap.fold(code) { rest, one -> rest.replace(one.text, "") }
            }
        assertEquals(emptyList<String>(), outside.keys.toList())
    }
}
