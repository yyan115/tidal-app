package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The downloads stay on the phone after a sign-out, and so does every setting that changes how
 * they play. A setting that works has its row in Settings.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SettingsWithoutAccountTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val ofDownloads = listOf(R.string.settings_allow_ai, R.string.normalization_title)
    private val ofTheAccount = listOf(
        R.string.settings_quality_wifi,
        R.string.settings_autoplay,
        R.string.status_offline,
        R.string.settings_download_folder
    )

    private fun isInTheList(text: Int): Boolean = runCatching {
        compose.onNodeWithTag("settings-list")
            .performScrollToNode(hasText(compose.activity.getString(text)))
    }.isSuccess

    // Fixes: Settings for Volume normalization and Allow AI content missing after a sign-out while downloads remain
    // Fixes the kind (table): Settings for Volume normalization and Allow AI content missing after a sign-out while downloads remain
    @Test fun theSettingsOfDownloadsAreThereAsLongAsThereAreDownloads() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(application).declareActionUnbindable(it) }
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val file = Track("local:1", "File", "Artist", localUri = "file:///f.flac")
        val download = Track("231101", "Download", "Artist", localUri = "file:///d.flac")
        var state by mutableStateOf(AppState())
        compose.setContent { OpenTuneTheme("dark") { SettingsScreen(state, model, {}, {}) } }
        // The state, whether its settings of downloads show, and those of the account.
        val rows = listOf(
            Triple(AppState(), false, false),
            Triple(AppState(local = listOf(file)), false, false),
            Triple(AppState(local = listOf(file, download)), true, false),
            Triple(AppState(signedIn = true), true, true),
            Triple(AppState(signedIn = true, local = listOf(download)), true, true)
        )
        for ((shown, downloads, account) in rows) {
            state = shown
            compose.waitForIdle()
            val name = "signed in ${shown.signedIn}, ${shown.local.map { it.title }}"
            assertEquals(name, ofDownloads.map { downloads }, ofDownloads.map(::isInTheList))
            assertEquals(name, ofTheAccount.map { account }, ofTheAccount.map(::isInTheList))
        }
    }
}
