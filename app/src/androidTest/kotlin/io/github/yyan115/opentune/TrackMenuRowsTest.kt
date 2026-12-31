package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The menu of a track has exactly the rows that suit the kind of track: a file on the device, a
 * download, or a song of TIDAL. A file has no page at TIDAL, a download is on the device already,
 * and a song that is only at TIDAL can be downloaded.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TrackMenuRowsTest {
    @get:Rule(order = -4)
    val queue = EmptyDownloadQueue()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private fun text(id: Int) = compose.activity.getString(id)
    private val saved = mutableListOf<String>()
    private var downloadUri: Uri? = null

    @Before fun prepare() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(theme = "dark", welcomeDone = true, offline = false, allowAiContent = true)
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @After fun clean() {
        compose.runOnIdle { model.settings { it.copy(allowAiContent = true) } }
        saved.forEach(app.library::removeLocal)
        val _ = downloadUri?.let(app.downloadFiles::delete)
    }

    /** Saves a picture of the screen, so that a failed wait shows what the screen held. */
    private fun screenshot(name: String) {
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (
            output?.let(::File)
                ?: File(compose.activity.getExternalFilesDir(null), "screenshots")
            ).apply { mkdirs() }
        val bitmap = DisplayPicture.asItIs() ?: return
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun openMenuOf(title: String) {
        // The list shows only the rows on the screen, and on a small screen with the rows that
        // other tests left behind the track is below the screen. The scroll goes to the track
        // whether the row exists yet or not, and it repeats until the library holds the track.
        try {
            compose.waitUntil(10_000) {
                runCatching {
                    compose.onNodeWithTag("device-list").performScrollToNode(hasText(title))
                }.isSuccess
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            screenshot("menu-list-without-${title.replace(' ', '-')}")
            throw failure
        }
        compose.onAllNodesWithContentDescription(
            text(R.string.track_options).replace("%1\$s", title)
        ).onFirst().performClick()
    }

    private fun rows(present: List<Int>, absent: List<Int>) {
        // The sheet of the menu is a window of its own, which can come after the tap is over.
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(text(present.first())) and hasClickAction())
                    .fetchSemanticsNodes().isNotEmpty()
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            screenshot("menu-without-rows")
            throw failure
        }
        for (id in present) {
            compose.onAllNodes(hasText(text(id)) and hasClickAction()).assertCountEquals(1)
        }
        for (id in absent) compose.onAllNodesWithText(text(id)).assertCountEquals(0)
    }

    @Test fun aSongWhoseFileIsMissingHasNoRowThatNeedsTheFile() {
        val track = Track("local:missing:menu", "Menu Missing", "Menu Artist")
        val playlist = app.library.createPlaylist("Menu playlist")
        app.library.addToPlaylist(playlist.id, track)
        saved += track.id
        compose.runOnIdle {
            model.open(Release(playlist.id, playlist.title, "", type = ReleaseType.PLAYLIST))
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("file-missing").fetchSemanticsNodes().size == 1
        }
        val options = text(R.string.track_options).replace("%1\$s", "Menu Missing")
        // On a small screen the song lies at the lower edge of the list, and a tap can miss it.
        compose.onNodeWithTag("detail-list").performScrollToNode(hasContentDescription(options))
        compose.onAllNodesWithContentDescription(options).onFirst().performClick()
        rows(
            present = listOf(
                R.string.track_save,
                R.string.playlist_add,
                R.string.track_remove_from_playlist
            ),
            absent = listOf(
                R.string.track_play_next,
                R.string.track_add_queue,
                R.string.action_download
            )
        )
    }

    @Test fun aSongThatMayNotPlayHasNoRowThatWouldPlayIt() {
        val file = File(app.filesDir, "menu-marked.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        val track = Track(
            "local:menu-marked",
            "Menu Marked",
            "Menu Artist",
            "Menu Album",
            durationMs = 30_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "FLAC",
            ai = true
        )
        app.library.save(track)
        saved += track.id
        compose.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        openMenuOf("Menu Marked")
        rows(
            present = listOf(
                R.string.track_save,
                R.string.playlist_add,
                R.string.track_details,
                R.string.track_remove_file
            ),
            absent = listOf(
                R.string.track_play_next,
                R.string.track_add_queue,
                R.string.action_download,
                R.string.track_radio
            )
        )
    }

    @Test fun aMarkedSongKeepsEveryRowWhileAiContentIsAllowed() {
        val file = File(app.filesDir, "menu-marked.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        val track = Track(
            "local:menu-marked",
            "Menu Marked",
            "Menu Artist",
            "Menu Album",
            durationMs = 30_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "FLAC",
            ai = true
        )
        app.library.save(track)
        saved += track.id
        openMenuOf("Menu Marked")
        rows(
            present = listOf(
                R.string.track_save,
                R.string.track_play_next,
                R.string.track_add_queue,
                R.string.playlist_add,
                R.string.track_details,
                R.string.track_remove_file
            ),
            absent = emptyList()
        )
    }

    @Test fun aFileOnTheDeviceHasNoRowForTheServiceAndCanBeRemovedFromTheLibrary() {
        val file = File(app.filesDir, "menu-test.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        val track = Track(
            "local:menu-file",
            "Menu File",
            "Menu Artist",
            "Menu Album",
            durationMs = 30_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "FLAC"
        )
        app.library.save(track)
        saved += track.id
        openMenuOf("Menu File")
        rows(
            present = listOf(
                R.string.track_save,
                R.string.track_play_next,
                R.string.track_add_queue,
                R.string.playlist_add,
                R.string.track_details,
                R.string.track_remove_file
            ),
            absent = listOf(
                R.string.action_download,
                R.string.track_go_album,
                R.string.track_go_artist,
                R.string.track_radio,
                R.string.album_credits,
                R.string.track_share,
                R.string.track_remove_local
            )
        )
    }

    @Test fun aDownloadIsOnTheDeviceAndHasItsPagesAndCanBeRemoved() = runBlocking {
        app.settings.update { it.copy(downloadFolder = "") }
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { it.readBytes() }
        val stored = app.downloadFiles.create("2300020", "Menu Download test.flac", "audio/flac") {
            it.write(bytes)
        }
        downloadUri = stored.uri
        val track = Track(
            "2300020", "Menu Download", "Menu Artist", "Menu Album",
            albumId = "98", artistId = "99",
            durationMs = 30_000, localUri = stored.uri.toString(), quality = "FLAC"
        )
        app.library.save(track)
        saved += track.id
        openMenuOf("Menu Download")
        // Nobody is signed in, so the rows that need an account are not there. A download keeps the
        // pages of its album and its artist.
        rows(
            present = listOf(
                R.string.track_save, R.string.track_play_next, R.string.track_add_queue,
                R.string.playlist_add, R.string.track_go_album, R.string.track_go_artist,
                R.string.track_share, R.string.track_details, R.string.track_remove_local
            ),
            absent = listOf(
                R.string.action_download,
                R.string.track_radio,
                R.string.album_credits,
                R.string.track_remove_file
            )
        )
    }

    // Fixes: Typed text and open dialogs lost when the theme changes or Android ends the app
    @Test fun theQuestionBeforeAFileIsRemovedStaysWhenTheScreenIsBuiltAgain() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(app.filesDir, "menu-remove.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        val track = Track(
            "local:menu:remove",
            "Menu Remove",
            "Menu Artist",
            localUri = Uri.fromFile(file).toString()
        )
        app.library.save(track)
        saved += track.id
        openMenuOf("Menu Remove")
        val row = hasText(text(R.string.track_remove_file)) and hasClickAction()
        compose.waitUntilDisplayed(row)
        compose.onNode(row).performClick()
        // The question comes over the list of the device, where no playlist is open.
        compose.waitUntilDisplayed(hasText(text(R.string.track_remove_title)))
        compose.activityRule.scenario.recreate()
        val remove = hasText(text(R.string.action_remove)) and hasClickAction()
        compose.waitUntilDisplayed(remove)
        compose.onNode(remove).performClick()
        compose.waitUntil(10_000) { app.library.localTracks().none { it.id == track.id } }
        val _ = file.delete()
    }
}
