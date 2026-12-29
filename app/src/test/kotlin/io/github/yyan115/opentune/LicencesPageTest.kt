package io.github.yyan115.opentune

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.LicencesPage
import io.github.yyan115.opentune.ui.OpenTuneTheme
import java.util.Locale
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The list of the licences, which the app reads from a file of its own. */
@RunWith(RobolectricTestRunner::class)
class LicencesPageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theWayBackToTheListShowsItAtOnce() {
        var open by mutableStateOf(true)
        compose.setContent { OpenTuneTheme("dark") { if (open) LicencesPage({}) } }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("licences-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { open = false }
        compose.onNodeWithTag("licences-list").assertDoesNotExist()
        // The clock stands still, so the first thing that the page shows can be seen.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            open = true
            Snapshot.sendApplyNotifications()
        }
        val spinner = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
        var frames = 0
        while (compose.onAllNodes(spinner or hasTestTag("licences-list")).isEmpty()) {
            assertTrue("The page shows nothing", ++frames < 10)
            compose.mainClock.advanceTimeByFrame()
        }
        compose.onNodeWithTag("licences-list").assertExists()
    }

    @Test fun theListHasTheNameOfTheAppInTheLanguageOfTheScreen() {
        val english = ApplicationProvider.getApplicationContext<Context>()
        val pseudo = english.createConfigurationContext(
            Configuration(english.resources.configuration).apply {
                setLocale(Locale.forLanguageTag("en-XA"))
            }
        )
        var context by mutableStateOf(english)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
                LocalResources provides context.resources
            ) { OpenTuneTheme("dark") { key(context) { LicencesPage({}) } } }
        }
        for (next in listOf(english, pseudo, english)) {
            compose.runOnIdle { context = next }
            val name = next.getString(R.string.brand_name)
            compose.waitUntil(name, 10_000) { !compose.onAllNodes(hasText(name)).isEmpty() }
        }
        assertNotEquals(
            english.getString(R.string.brand_name),
            pseudo.getString(R.string.brand_name)
        )
    }

    private fun SemanticsNodeInteractionCollection.isEmpty() = fetchSemanticsNodes().isEmpty()
}
