package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.work.NetworkType
import io.github.yyan115.opentune.data.DownloadRequests
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class DownloadRulesTest {
    @Test fun wifiOnlyNeedsAnUnmeteredNetworkAndMobileDataAllowsAnyConnection() {
        assertEquals(NetworkType.UNMETERED, DownloadRequests.networkTypeFor(true))
        assertEquals(NetworkType.CONNECTED, DownloadRequests.networkTypeFor(false))
    }

    /**
     * The app looks for waiting downloads on a thread of its own when it starts, and it can see the
     * ones that a test adds. Without a WorkManager it fails there, and a later test of a screen in
     * the same process fails with that error. A run of the queue that ends needs one too.
     */
    @Test fun aTestThatLetsADownloadWaitHasAWorkManager() {
        val adds = Regex("""downloads\.(list\b|add\()""")
        val files = File("src/test").walkTopDown().filter { it.extension == "kt" }
            .associate { it.name to it.readText() }.filterValues(adds::containsMatchIn)
        assertTrue("Only ${files.keys}", files.size >= 5)
        val starts = listOf("initializeTestWorkManager(", "WorkManager.initialize(")
        val without = files.filterValues { text -> starts.none { it in text } }.keys
        assertEquals(emptySet<String>(), without)
    }
}
