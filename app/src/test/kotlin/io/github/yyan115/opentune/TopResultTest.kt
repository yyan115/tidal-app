package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.SearchScreen
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The song under "Top result" is the one that plays after a tap on it. The search page, the model
 * and the player service run as in the app.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class TopResultTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val sound by lazy {
        Uri.fromFile(Songs(app.filesDir, count = 1, seconds = 60).file("song-0")).toString()
    }
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var model: MainViewModel
    private val state = mutableStateOf(AppState())

    /** The clock of the made-up answers. Each song is read a moment after the one before it. */
    private var readAt = 1_000L

    private fun song(id: String, title: String = "Hello $id") =
        Track(id, title, "Artist", localUri = sound, addedAt = readAt++)

    /** What a search finds. The top result is read from the answer after the lists. */
    private inner class Case(
        val name: String,
        val onDevice: List<Track>,
        val found: List<Track>,
        val top: Track = song("7")
    )

    private val cases by lazy {
        val match = song("local:1", "Hello Goodbye")
        val downloaded = song("7").copy(quality = "FLAC · 24-bit · 96 kHz")
        listOf(
            Case("a match on the phone stands first", listOf(match), listOf(song("7"), song("8"))),
            Case("another song stands first", emptyList(), listOf(song("5"), song("7"))),
            Case("the list does not hold it", listOf(match), listOf(song("5"), song("6"))),
            Case("it is downloaded", listOf(match, downloaded), listOf(song("5"), song("7"))),
            Case("it is the first song", emptyList(), listOf(song("7"), song("5")))
        )
    }

    @Before fun start() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        )
        // The usual maker of the models keeps the app of the first test of the run.
        val models =
            ViewModelProvider(compose.activity, ViewModelProvider.AndroidViewModelFactory(app))
        model = models[MainViewModel::class.java]
        val _ = models[PagesViewModel::class.java]
        until("the screen knows the player") { model.state.value.playback.known }
        compose.setContent {
            OpenTuneTheme("dark") { SearchScreen(state.value, model, {}, {}) }
        }
    }

    @After fun stop() {
        model.stopPlayback()
        until("the player is empty") { held.mediaItemCount == 0 }
        compose.activity.viewModelStore.clear()
        service.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val held get() = checkNotNull(PlaybackService.openSession).player

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    // Fixes: Another song playing after a tap on the top search result
    @Test fun theTopResultIsTheSongThatPlaysWhateverTheListHolds() {
        for (case in cases) {
            compose.runOnIdle {
                model.stopPlayback()
                state.value = AppState(
                    signedIn = true,
                    local = case.onDevice,
                    searchQuery = "hello",
                    search = SearchResult(case.found, topTrack = case.top, query = "hello")
                )
            }
            until("an empty player") { held.mediaItemCount == 0 }
            // The song stands under "Top result" and again among the tracks below it.
            compose.onAllNodes(hasText(case.top.title)).onFirst().performClick()
            until("${case.name}: a queue") { held.mediaItemCount > 0 }
            assertEquals(case.name, "7", held.currentMediaItem?.mediaId)
            val listed = (case.onDevice + case.found).map(Track::id).distinct()
            assertEquals(
                "${case.name}: the songs of the list follow",
                if ("7" in listed) listed else listOf("7") + listed,
                List(held.mediaItemCount) { held.getMediaItemAt(it).mediaId }
            )
        }
    }

    private val screens by lazy {
        File("src/main/kotlin/io/github/yyan115/opentune/ui")
            .listFiles { file -> file.extension == "kt" }.orEmpty()
            .associate { it.name to SourceText.code(it.readText()) }
    }

    private fun calls(code: String) = SourceText.find(code, "play|playTracks")

    /**
     * Where a screen of [code] looks a place up, when it plays songs. The place can be looked up on
     * a line before the call. The model is no screen: it finds the song of a link by its id and
     * plays it alone when the album does not hold it.
     */
    private fun lookups(file: String, code: String): List<String> {
        if (calls(code).isEmpty()) return emptyList()
        val inCalls = calls(code).filter { "indexOf" in it.squeezed }.map { it.line }
        val elsewhere = if (file == "MainViewModel.kt") {
            emptyList()
        } else {
            Regex("""\b(indexOf\w*|binarySearch\w*)\s*[({]""").findAll(code)
                .map { SourceText.lineAt(code, it.range.first) }.toList()
        }
        return (inCalls + elsewhere).distinct().map { "$file:$it" }
    }

    /**
     * A search of the list for a copy of the song compares every field, and one that differs gives
     * the first song of the list. The model finds the song by its id.
     */
    // Fixes the kind (rule): Another song playing after a tap on the top search result
    @Test fun noScreenLooksUpTheTappedSongItself() {
        assertTrue("The calls are not found", screens.values.sumOf { calls(it).size } > 10)
        assertEquals(
            "Give the song to play(list, song), which finds it by its id",
            emptyList<String>(),
            screens.flatMap { (file, code) -> lookups(file, code) }
        )
    }

    /** The rule sees a place that is looked up in the call, and one that is looked up before it. */
    @Test fun aPlaceThatIsLookedUpBeforeTheCallIsFound() {
        val written = mapOf(
            "vm.play(songs, songs.indexOf(track))" to 1,
            "val place = songs.indexOfFirst { it.id == hero.id }\nvm.play(songs, place)" to 1,
            "val place = songs.indexOf(hero).coerceAtLeast(0)\nvm.play(songs, place)" to 1,
            "vm.play(songs, track)" to 0
        )
        for ((code, found) in written) assertEquals(code, found, lookups("A.kt", code).size)
    }
}
