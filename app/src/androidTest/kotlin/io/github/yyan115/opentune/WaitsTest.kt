package io.github.yyan115.opentune

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A wait whose limit counts only while the phone runs, and the scroll to a row that comes late. */
@RunWith(AndroidJUnit4::class)
class WaitsTest {
    @get:Rule val compose = createComposeRule()

    /** A time that only the test moves, which the clock of the phone counts a look later. */
    private class MadeUpTime : PhoneClock() {
        var time = 0L
        var stood = 0L
        var looks = 0L

        override fun now() = time

        override fun stoodStill() = stood

        override fun counts() = looks
    }

    @Test fun aStopOfThePhoneIsNoPartOfTheLimit() {
        val clock = MadeUpTime()
        var look = 0
        compose.waitUntilWhileThePhoneRuns(5_000, clock) {
            look++
            if (look == 1) clock.time += 6_000
            // The clock counts the stop a moment after the wait goes on, and looks on after it.
            if (look == 2) clock.stood += 5_750
            clock.looks++
            look == 6
        }
        assertEquals(6, look)
    }

    @Test fun aStateThatNeverComesFailsAfterTheLimit() {
        val clock = MadeUpTime()
        val failure = assertThrows(AssertionError::class.java) {
            compose.waitUntilWhileThePhoneRuns(5_000, clock) {
                clock.time += 100
                clock.looks++
                false
            }
        }
        assertEquals(
            "The state did not come in 5000 ms in which the phone ran",
            failure.message
        )
        // 50 looks reach the limit, and two more come before the wait gives up.
        assertEquals(53, clock.looks)
    }

    private var loaded by mutableStateOf(false)

    private fun showAList(songs: Int) = compose.setContent {
        val spinner = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.loading)
        LazyColumn(Modifier.fillMaxSize().testTag("list")) {
            items(40) { Text("Row $it", Modifier.height(48.dp)) }
            if (loaded) {
                items(songs) { Text("Song $it", Modifier.height(48.dp)) }
            } else {
                item { Box(Modifier.height(48.dp).semantics { contentDescription = spinner }) }
            }
        }
    }

    // Compose does not count the late message as work, as it does not count a reading beside the
    // main thread.
    private fun loadLate() {
        val _ = Handler(Looper.getMainLooper()).postDelayed({ loaded = true }, 1_000)
    }

    @Test fun aRowThatIsReadAfterThePageOpenedIsScrolledTo() {
        showAList(20)
        loadLate()
        compose.scrollToRow(compose.onNodeWithTag("list"), hasText("Song 10"))
        val _ = compose.onNodeWithText("Song 10").assertExists()
    }

    @Test fun aListThatHasLoadedWithoutTheRowFails() {
        loaded = true
        showAList(5)
        val _ = assertThrows(AssertionError::class.java) {
            compose.scrollToRow(compose.onNodeWithTag("list"), hasText("Song 10"))
        }
    }
}
