package io.github.yyan115.opentune

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.appThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The list of known findings may only shrink. Each entry has to occur in the setting that it
 * names, so an entry that a fix has made obsolete fails here until it is taken out.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AccessibilityKnownFindingsTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val shown = mutableStateOf<(@Composable () -> Unit)?>(null)

    @Before fun start() {
        compose.setContent { shown.value?.let { content -> key(content) { content() } } }
    }

    private fun show(known: AccessibilityChecks.Known) {
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val case = ScreenCatalog.cases().first {
            it.screen == known.screen && it.state == known.state
        }
        shown.value = {
            // The entry names a setting in dp. A window that is smaller than the setting makes
            // the dp smaller in the same measure, so that the layout is the one that the entry
            // names on every screen, and the finding does not depend on the screen of the run.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val fit = minOf(1f, maxWidth.value / known.width, maxHeight.value / known.height)
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density * fit, known.scale)
                ) {
                    OpenTuneTheme(appThemes.first().id) {
                        Surface(
                            Modifier.size(known.width.dp, known.height.dp)
                                .testTag("matrix-screen"),
                            color = MaterialTheme.colorScheme.background
                        ) { case.content(model) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun everyKnownFindingStillOccursInTheSettingThatNamesIt() {
        assumeTrue(
            "The checks run on Android ${AccessibilityChecks.FIRST_VERSION} and later",
            Build.VERSION.SDK_INT >= AccessibilityChecks.FIRST_VERSION
        )
        val gone = AccessibilityChecks.known.filterNot { known ->
            show(known)
            AccessibilityChecks.findings(compose).any(known::names)
        }
        assertTrue(
            "These entries no longer occur and are taken out of the list: ${gone.map {
                it.screen + " " + it.state + " " + it.message.take(60)
            }}",
            gone.isEmpty()
        )
    }

    @Test fun everyKnownFindingNamesAScreenOfTheCatalogAndGivesItsReason() {
        val cases = ScreenCatalog.cases().map { it.screen to it.state }.toSet()
        for (known in AccessibilityChecks.known) {
            assertTrue(
                "${known.screen} (${known.state}) is in the catalog",
                known.screen to known.state in cases
            )
            assertTrue("The entry for ${known.screen} gives a reason", known.reason.length > 30)
        }
        assertEquals(
            "An entry is listed once",
            AccessibilityChecks.known.size,
            AccessibilityChecks.known.map {
                listOf(it.screen, it.element, it.check, it.message)
            }.toSet().size
        )
    }

    @Test fun aControlWithNoLabelIsFound() {
        assumeTrue(Build.VERSION.SDK_INT >= AccessibilityChecks.FIRST_VERSION)
        shown.value = { Box(Modifier.size(60.dp).clickable {}) }
        val found = AccessibilityChecks.findings(compose)
        assertTrue(
            "The control with no label is found: $found",
            found.any { it.check == "SpeakableTextPresentCheck" }
        )
    }
}
