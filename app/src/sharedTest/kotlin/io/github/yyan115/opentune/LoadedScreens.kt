package io.github.yyan115.opentune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.CarouselLayout
import io.github.yyan115.opentune.core.CarouselModule
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.LibraryStore.PlayCount
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.AvoidRepeatsContent
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.DebugLogState
import io.github.yyan115.opentune.ui.FileFacts
import io.github.yyan115.opentune.ui.ListenContent
import io.github.yyan115.opentune.ui.ListeningStats
import io.github.yyan115.opentune.ui.MainViewModel.ExcludedTrack
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageUi
import io.github.yyan115.opentune.ui.SourceDetailsSheet
import io.github.yyan115.opentune.ui.StatisticsContent

/**
 * The screens that load what they show, from the library, from a file or from TIDAL, in the states
 * that they go through. Each is shown with data that is given to it, so that what it shows does not
 * depend on when a read ends.
 */
@UnstableApi
internal object LoadedScreens {
    /** A fixed moment, so that a date on a screen is the same on every day. */
    private const val NOW = 1_700_000_000_000L
    private const val HOUR = 3_600_000L

    fun cases(signedIn: AppState): List<ScreenCase> =
        home(signedIn) + sourceDetails() + debugLog() + avoidRepeats() + statistics()

    private fun home(signedIn: AppState): List<ScreenCase> {
        fun both(page: PageUi) = mapOf(PageRoute.ForYou.key to page, PageRoute.Home.key to page)
        val mixes = PageFixtures.page(
            CarouselModule(
                "mixes",
                "Custom mixes",
                CarouselLayout.MIXES,
                Fixtures.albums.map { it.copy(type = ReleaseType.MIX) }
            )
        )
        val albums = PageFixtures.page(
            CarouselModule("albums", "New albums", CarouselLayout.ALBUMS, Fixtures.albums)
        )
        val loaded = mapOf(
            PageRoute.ForYou.key to PageUi(mixes),
            PageRoute.Home.key to PageUi(albums)
        )
        val nothing = PageUi(PageFixtures.page())
        val offline = signedIn.copy(
            settings = Settings(welcomeDone = true, offline = true),
            library = Fixtures.library
        )
        val starting = AppState(signedIn = true, settings = offline.settings)
        val elsewhere = starting.copy(recent = signedIn.recent, library = Fixtures.library)
        return listOf(
            Triple("signed out and empty", AppState(), emptyMap<String, PageUi>()),
            Triple("signed in, pages loading", signedIn, both(PageUi(loading = true))),
            Triple("signed in, pages loaded", signedIn, loaded),
            Triple("signed in, pages failed", signedIn, both(PageUi(error = Fixtures.failure))),
            Triple("pages without content", AppState(signedIn = true), both(nothing)),
            Triple("offline", offline, emptyMap()),
            Triple("offline, library loading", starting, emptyMap()),
            Triple("offline, no played track on the device", elsewhere, emptyMap())
        ).map { (name, state, entries) ->
            ScreenCase("ListenScreen", name, "loading" !in name && "failed" !in name) { vm ->
                ListenContent(state, vm, viewModel(), entries, {}, {}, {}, {}, {}, {})
            }
        }
    }

    private fun sourceDetails(): List<ScreenCase> {
        val download = FileFacts(
            "Music › OpenTune",
            "Artist number 2 - Song number 2 with a title that is long enough to wrap.flac",
            null,
            31_457_280
        )
        val file = FileFacts("Music › Lossless", "Song number 3.flac", "Lossless", 27_262_976)
        return listOf(
            Triple("streamed", Fixtures.track(1), null),
            Triple("downloaded", Fixtures.track(2, onDevice = true), download),
            Triple("file", Fixtures.track(3, file = true), file),
            Triple("file, loading", Fixtures.track(3, file = true), null)
        ).map { (name, track, facts) ->
            ScreenCase("SourceDetailsSheet", name, known = "loading" !in name) {
                SourceDetailsSheet(track.quality.orEmpty(), track, null, null, facts) {}
            }
        }
    }

    private fun debugLog(): List<ScreenCase> {
        val song = DebugLog.Song("fx1", "\"Song number 1\" by Artist number 1")
        val header = listOf(
            "OpenTune 1.2.3 · installed from a file",
            "Google Pixel 9 · Android 16 (API 36, build BP2A.250605.031) · Wi-Fi",
            "Quality Max, mobile High · bit-perfect off · equalizer off · normalization off",
            "Outputs: phone speaker · USB A USB DAC with a long product name"
        )
        // The log is longer than every screen, as it is on a phone, so the page opens at its end.
        val entries = (1..80L).map {
            DebugLog.Entry(Category.PLAYER, NOW + it * HOUR, "now playing: chosen", song)
        } + DebugLog.Entry(
            Category.ERROR,
            NOW + 81 * HOUR,
            "PAGE_LOAD_FAILED: home: IOException: timeout after 20000 ms, no earlier page kept"
        )
        return listOf(
            ScreenCase("DebugLogPage", "loading", known = false) {
                DebugLogContent(remember { DebugLogState() })
            },
            ScreenCase("DebugLogPage", "loaded") {
                DebugLogContent(
                    remember {
                        DebugLogState().also {
                            it.header = header
                            it.entries = entries
                        }
                    }
                )
            }
        )
    }

    /**
     * The list holds one song. The button of each song has the same words, which the accessibility
     * checks report for a second one.
     */
    private fun avoidRepeats(): List<ScreenCase> {
        val excluded = listOf(ExcludedTrack(Fixtures.track(1), NOW - 5 * HOUR))
        return listOf(
            Triple("default", 0, null),
            Triple("loading", 1440, null),
            Triple("loaded, no song avoided", 1440, emptyList<ExcludedTrack>()),
            Triple("loaded, a song avoided", 1440, excluded)
        ).map { (name, minutes, songs) ->
            ScreenCase("AvoidRepeatsPage", name, known = songs != null || minutes == 0) {
                val settings = Settings(welcomeDone = true, avoidRepeatMinutes = minutes)
                AvoidRepeatsContent(AppState(settings = settings), songs, NOW, {}, {})
            }
        }
    }

    /**
     * The page sits under the top bar of the app. The case gives it the space of the status bar, so
     * that the clock of the emulator does not draw over its first row.
     */
    private fun statistics(): List<ScreenCase> {
        val songs = Fixtures.tracks(20)
        val played = ListeningStats(
            1_234,
            81,
            42,
            songs.mapIndexed { index, song -> PlayCount(song, 120 - index, 0) },
            songs.mapIndexed { index, song -> song.artist to 120 - index }
        )
        return listOf(
            "loading" to null,
            "loaded, no song played" to ListeningStats(0, 0, 0, emptyList(), emptyList()),
            "loaded, songs played" to played
        ).map { (name, stats) ->
            ScreenCase("StatisticsPage", name, known = stats != null) {
                Box(Modifier.statusBarsPadding()) { StatisticsContent(stats, 30) {} }
            }
        }
    }
}
