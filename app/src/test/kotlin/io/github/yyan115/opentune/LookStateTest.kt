package io.github.yyan115.opentune

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.playback.EqualizerInfo
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.CreditsSheet
import io.github.yyan115.opentune.ui.CreditsUi
import io.github.yyan115.opentune.ui.ListStatus
import io.github.yyan115.opentune.ui.ListenContent
import io.github.yyan115.opentune.ui.LyricsPanel
import io.github.yyan115.opentune.ui.LyricsStatus
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.MoveToFolderDialog
import io.github.yyan115.opentune.ui.NowPlayingScreen
import io.github.yyan115.opentune.ui.OpenTuneIcons
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageUi
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.PlaybackState
import io.github.yyan115.opentune.ui.PlayerSheet
import io.github.yyan115.opentune.ui.TuneTonalButton
import io.github.yyan115.opentune.ui.appThemes
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.util.ReflectionHelpers

/** What a screen says of a state: a failed load, a song without an album, a missing account. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class LookStateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    private fun model(): MainViewModel {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        return ViewModelProvider(compose.activity)[MainViewModel::class.java]
    }

    // Fixes: Home not saying that a part of it failed to load
    @Test fun homeSaysWhichPartFailedAboveTheRowsThatItHas() {
        val model = model()
        val pages = ViewModelProvider(compose.activity)[PagesViewModel::class.java]
        val state = AppState(
            signedIn = true,
            albums = listOf(Release("1", "Saved album", "Artist"))
        )
        val entries = mapOf(
            PageRoute.ForYou.key to PageUi(error = "This part did not load"),
            PageRoute.Home.key to PageUi(page = PageData("home", "Home", emptyList()))
        )
        compose.setContent {
            OpenTuneTheme("dark") {
                ListenContent(state, model, pages, entries, {}, {}, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText("This part did not load").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.action_retry)).assertIsDisplayed()
    }

    // Fixes: From the album above a song without an album
    @Test fun aSongWithoutAnAlbumIsOnlyNowPlaying() {
        val model = model()
        val state = AppState(
            playback = PlaybackState(
                queue = listOf(Track("local:a", "A song of a file", "Artist")),
                index = 0
            )
        )
        compose.setContent {
            OpenTuneTheme("dark") {
                val scope = rememberCoroutineScope()
                val sheet = androidx.compose.runtime.remember { PlayerSheet(true, scope) }
                NowPlayingScreen(state, model, sheet, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText(app.getString(R.string.player_now_playing)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.player_from_album), ignoreCase = true)
            .assertDoesNotExist()
    }

    // Fixes: Lyrics asking for a connection after a sign-out
    @Test fun lyricsWithoutAnAccountSayThatASignInIsNeeded() {
        val model = model()
        compose.setContent {
            OpenTuneTheme("dark") {
                LyricsPanel(AppState(lyricsStatus = LyricsStatus.SignedOut), model)
            }
        }
        compose.onNodeWithText(app.getString(R.string.error_sign_in_required)).assertIsDisplayed()
    }

    // Fixes: Credits asking to try again without a Retry button
    @Test fun creditsThatFailedOfferToLoadAgain() {
        val asked = mutableListOf<List<String>>()
        compose.setContent {
            OpenTuneTheme("dark") {
                CreditsSheet(
                    CreditsUi(
                        "An album",
                        loading = false,
                        error = "No connection",
                        kind = "albums",
                        id = "7"
                    ),
                    {},
                    {},
                    onRetry = { kind, id, title -> asked += listOf(kind, id, title) }
                )
            }
        }
        compose.onNodeWithText(app.getString(R.string.action_retry)).performClick()
        compose.runOnIdle { assertEquals(listOf(listOf("albums", "7", "An album")), asked) }
    }

    // Fixes the kind (table): Credits asking to try again without a Retry button
    @Test fun whatFailedToLoadInASheetOrADialogOffersToLoadAgain() {
        var tries = 0
        var dialog by mutableStateOf(false)
        compose.setContent {
            OpenTuneTheme("dark") {
                if (dialog) {
                    MoveToFolderDialog(
                        Release("p", "Playlist", ""),
                        emptyList(),
                        ListStatus.Failed("No connection"),
                        { tries++ },
                        {},
                        {}
                    )
                } else {
                    CreditsSheet(
                        CreditsUi("An album", loading = false, error = "No connection"),
                        {},
                        {},
                        onRetry = { _, _, _ -> tries++ }
                    )
                }
            }
        }
        for ((count, inDialog) in listOf(false, true).withIndex()) {
            dialog = inDialog
            compose.onNodeWithText(app.getString(R.string.action_retry)).performClick()
            compose.runOnIdle { assertEquals(count + 1, tries) }
        }
    }

    // Fixes the kind (table): Home not saying that a part of it failed to load
    @Test fun homeSaysWhyForEveryPartThatFailed() {
        val model = model()
        val pages = ViewModelProvider(compose.activity)[PagesViewModel::class.java]
        val state = AppState(signedIn = true, albums = listOf(Release("1", "Saved", "Artist")))
        var failed by mutableStateOf(listOf<PageRoute>())
        compose.setContent {
            val entries = listOf(PageRoute.ForYou, PageRoute.Home).associate { route ->
                route.key to if (route in failed) {
                    PageUi(error = "${route.key} did not load")
                } else {
                    PageUi(page = PageData(route.key, "Page", emptyList()))
                }
            }
            OpenTuneTheme("dark") {
                ListenContent(state, model, pages, entries, {}, {}, {}, {}, {}, {})
            }
        }
        val cases = listOf(
            listOf(PageRoute.ForYou),
            listOf(PageRoute.Home),
            listOf(PageRoute.ForYou, PageRoute.Home)
        )
        for (which in cases) {
            failed = which
            for (route in which) {
                compose.onNodeWithText("${route.key} did not load").performScrollTo()
                    .assertIsDisplayed()
            }
        }
    }

    // Fixes the kind (table): From the album above a song without an album
    @Test fun theHeaderNamesWhereASongCameFromOnlyWhenItKnows() {
        val model = model()
        var shown by mutableStateOf("" to "")
        compose.setContent {
            val (album, list) = shown
            val state = AppState(
                playback = PlaybackState(
                    queue = listOf(Track("local:a", "A song", "Artist", album)),
                    index = 0,
                    source = list
                )
            )
            OpenTuneTheme("dark") {
                val scope = rememberCoroutineScope()
                val sheet = androidx.compose.runtime.remember { PlayerSheet(true, scope) }
                NowPlayingScreen(state, model, sheet, {}, {}, {}, {})
            }
        }
        val from = app.getString(R.string.player_from_album)
        val cases = listOf("" to "", "An album" to "", "" to "A list", "An album" to "A list")
        for (case in cases) {
            shown = case
            compose.waitForIdle()
            val albumOnly = case.first.isNotEmpty() && case.second.isEmpty()
            compose.onAllNodesWithText(from, ignoreCase = true)
                .assertCountEquals(if (albumOnly) 1 else 0)
        }
    }

    // Android keeps traces from version 11 on, which the builder of the test needs.
    @androidx.test.filters.SdkSuppress(minSdkVersion = 30)
    // Fixes: Android 11 freeze logged without what the app was doing
    // Fixes the kind (table): Android 11 freeze logged without what the app was doing
    @Test
    fun everyAndroidThatKeepsTracesIsAskedForThatOfAFrozenApp() {
        val manager = shadowOf(app.getSystemService(ActivityManager::class.java))
        val version = Build.VERSION.SDK_INT
        for ((round, sdk) in listOf(30, 31, version).withIndex()) {
            val exit = ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setReason(ApplicationExitInfo.REASON_ANR)
                .setDescription("Input dispatching timed out $sdk")
                .setImportance(100)
                .setTimestamp(System.currentTimeMillis() + round)
                .build()
            manager.addApplicationExitInfo(exit)
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
            try {
                DebugReport.recordExits(app)
            } finally {
                ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", version)
            }
            // Robolectric keeps no trace, and the line says so where the trace was asked for.
            val line = app.debugLog.entries().map { it.text }
                .single { "Input dispatching timed out $sdk" in it }
            assertTrue(line, line.endsWith("no trace"))
        }
    }

    // Fixes: Flat twice in the equalizer list
    // Fixes the kind (table): Flat twice in the equalizer list
    @Test fun thePresetsNameFlatOnceHoweverThePhoneWritesIt() {
        for (written in listOf("Flat", "FLAT", "flat")) {
            val phone = EqualizerInfo(
                -1500,
                1500,
                listOf(60, 230),
                listOf(
                    EqualizerInfo.Preset("Normal", listOf(300, 0)),
                    EqualizerInfo.Preset(written, listOf(0, 0))
                )
            )
            assertEquals(listOf("Flat", "Normal"), phone.choices("Flat").map { it.first })
        }
    }

    // Fixes: Disabled button brighter than a working one in the Obsidian theme
    // Fixes the kind (table): Disabled button brighter than a working one in the Obsidian theme
    @Test fun aButtonThatDoesNothingIsFainterThanOneThatWorksInEveryTheme() {
        var theme by mutableStateOf("obsidian")
        compose.setContent {
            OpenTuneTheme(theme) {
                Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                    Box(Modifier.size(8.dp).testTag("page"))
                    for (enabled in listOf(true, false)) {
                        TuneTonalButton({}, Modifier.testTag("$enabled"), enabled) { Text(" ") }
                    }
                }
            }
        }
        fun light(tag: String): Float {
            val picture = compose.onNodeWithTag(tag).captureToImage()
            return picture.toPixelMap()[picture.width / 4, picture.height / 2].luminance()
        }
        for (id in appThemes.map { it.id }) {
            theme = id
            compose.waitForIdle()
            val page = light("page")
            val disabled = abs(light("false") - page)
            val enabled = abs(light("true") - page)
            assertTrue("$id: $disabled beside $enabled", disabled < enabled)
        }
    }

    // Fixes: No-results icon drawn without the top of its circle
    // Fixes the kind (table): No-results icon drawn without the top of its circle
    @Test fun theIconOfNothingFoundHasTheTopOfItsLens() {
        compose.setContent {
            Icon(
                OpenTuneIcons.SearchOff,
                null,
                Modifier.size(96.dp).testTag("icon").background(Color.Black),
                tint = Color.White
            )
        }
        val picture = compose.onNodeWithTag("icon").captureToImage().toPixelMap()
        // The top of the lens stands at 10 across and 2.7 down, of the 24 of the drawing.
        val across = picture.width * 10 / 24
        val top = (picture.height * 2 / 24)..(picture.height * 4 / 24)
        assertTrue(top.any { picture[across, it].luminance() > 0.5f })
    }

    // Fixes: Sliders without a name for a screen reader
    @Test fun theSeekBarIsNamedByItsSong() {
        val model = model()
        val state = AppState(
            playback = PlaybackState(
                queue = listOf(Track("local:a", "Night walk", "Artist", "Album")),
                index = 0,
                duration = 200_000
            )
        )
        compose.setContent {
            OpenTuneTheme("dark") {
                val scope = rememberCoroutineScope()
                val sheet = androidx.compose.runtime.remember { PlayerSheet(true, scope) }
                NowPlayingScreen(state, model, sheet, {}, {}, {}, {})
            }
        }
        compose.onNode(
            androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsActions.SetProgress
            )
        ).assertContentDescriptionEquals("Night walk")
    }
}
