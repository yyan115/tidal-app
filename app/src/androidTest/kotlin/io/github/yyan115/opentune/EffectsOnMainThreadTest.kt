package io.github.yyan115.opentune

import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An effect of a screen that reads in the background continues on the main thread, as in the app.
 * With the earlier rule of the Compose tests it continued on the thread of the read, and the
 * screen could be composed and measured there while the main thread drew it. Now and then a test
 * ended with "Detected multithreaded access to SnapshotStateObserver" for that reason.
 */
@RunWith(AndroidJUnit4::class)
class EffectsOnMainThreadTest {
    @get:Rule val compose = createComposeRule()
    private val main = Looper.getMainLooper().thread

    @Test fun anEffectContinuesOnTheMainThreadAfterARead() {
        var read: Thread? = null
        var after: Thread? = null
        compose.setContent {
            var text by remember { mutableStateOf("Reading") }
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) { read = Thread.currentThread() }
                after = Thread.currentThread()
                text = "Done"
            }
            Text(text)
        }
        waitForText("Done")
        assertNotSame("The read is in the background", main, read)
        assertSame("The effect continued on the thread ${after?.name}", main, after)
    }

    @Test fun theStateOfAnEffectReachesTheScreenFromTheMainThread() {
        val threads = CopyOnWriteArrayList<String>()
        val observer = Snapshot.registerApplyObserver { _, _ ->
            val thread = Thread.currentThread()
            if (thread !== main) threads.add(thread.name)
        }
        try {
            compose.setContent {
                var text by remember { mutableStateOf("Reading") }
                LaunchedEffect(Unit) {
                    val read = withContext(Dispatchers.IO) { "Done" }
                    text = read
                }
                Text(text)
            }
            waitForText("Done")
        } finally {
            observer.dispose()
        }
        assertEquals("Threads that sent a state to the screen", emptyList<String>(), threads)
    }

    private fun waitForText(text: String) = compose.waitUntilWhileThePhoneRuns(5_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }
}
