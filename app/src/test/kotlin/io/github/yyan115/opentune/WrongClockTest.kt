package io.github.yyan115.opentune

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.LyricsStatus
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageUi
import io.github.yyan115.opentune.ui.PagesViewModel
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.util.ReflectionHelpers

/**
 * The clock of the phone ran a year ahead for a while and was put right. What the app noted in that
 * time counts as old, and not as news until that date.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WrongClockTest {
    private val stage = PageStage(total = 1).also { it.connect() }
    private val app = stage.app
    private val storage = FakeStorage.install(app)
    private val ahead = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(365)

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            if (System.nanoTime() > end) return
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun stamp(table: String, column: String) {
        app.library.writableDatabase.update(
            table,
            ContentValues().apply { put(column, ahead) },
            null,
            null
        )
    }

    /** A page that was loaded then is asked for again when it opens. */
    private fun pageIsAskedForAgain(): Boolean {
        val pages = PagesViewModel(app)
        val route = PageRoute.album("1")
        fun loaded() = pages.state.value[route.key]
        pages.load(route)
        until("the page") { loaded()?.page != null }
        val shown = ReflectionHelpers.getField<MutableStateFlow<Map<String, PageUi>>>(
            pages,
            "mutable"
        )
        shown.update { all -> all.mapValues { it.value.copy(loadedAt = ahead) } }
        val asked = stage.pagesAsked
        pages.load(route)
        until("a new request") { stage.pagesAsked > asked }
        return stage.pagesAsked > asked
    }

    /** A song that had no lyrics then is asked for again. */
    private fun lyricsAreAskedForAgain(): Boolean {
        val song = stage.songs().single()
        app.library.cache("shared", "lyrics:${song.id}", "")
        stamp("cloud_cache", "updated")
        val model = MainViewModel(app)
        val ui = ReflectionHelpers.getField<MutableStateFlow<AppState>>(model, "ui")
        ui.update { it.copy(playback = it.playback.copy(queue = listOf(song))) }
        model.loadLyrics()
        until("the lyrics") { model.state.value.lyricsStatus == LyricsStatus.Ready }
        return model.state.value.lyricsStatus == LyricsStatus.Ready
    }

    /** A folder that was scanned then is scanned again by itself. */
    private fun folderIsScannedAgain(): Boolean {
        val folder = app.library.addFolder(storage.tree.toString(), "Music")
        val song = SongFiles.wav(16, 48_000, 4_800) { it }
        fun songs() = app.library.folderTrackIds(folder.id)
            .mapNotNull { app.library.get(it)?.title }.sorted()

        fun awaitScans() = runBlocking {
            val _ = withTimeout(30_000) {
                app.folders.scans.first { scans -> scans[folder.id]?.running != true }
            }
        }
        val _ = storage.put("Old.wav", song)
        app.folders.rescan(folder)
        awaitScans()
        stamp("local_folders", "scanned_at")
        val _ = storage.put("New.wav", song)
        app.folders.rescanStale()
        awaitScans()
        return songs() == listOf("New", "Old")
    }

    /** A page that is stored after that time stays, and the ones from that time make room. */
    private fun newPagesAreKept(): Boolean {
        fun kinds() = app.library.cacheKinds("9", "page:")
        kinds().forEach { val _ = app.library.cache("9", it) }
        repeat(60) { app.library.cache("9", "page:old$it", "x") }
        stamp("cloud_cache", "updated")
        val route = PageRoute.album("2")
        PagesViewModel(app).load(route)
        fun kept() = "page:${route.key}" in kinds() && kinds().size == 60
        until("the pruning", ::kept)
        return kept()
    }

    /** A stop of the app after the clock was put right is written to the debug log. */
    private fun laterStopsAreLogged(): Boolean {
        // Android keeps a record of earlier stops from Android 11 on, and the test runs on 16.
        if (Build.VERSION.SDK_INT < 30) return false
        val store = app.getSharedPreferences("debug", Context.MODE_PRIVATE)
        val _ = store.edit().putLong("exit", ahead).commit()
        val activities = app.getSystemService(ActivityManager::class.java)
        shadowOf(activities).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(app.packageName)
                .setPid(1)
                .setReason(ApplicationExitInfo.REASON_CRASH_NATIVE)
                .setTimestamp(System.currentTimeMillis() - 1_000)
                .build()
        )
        fun lines() = app.debugLog.entries().count {
            "previous run" in it.text ||
                "native" in it.text
        }
        val before = lines()
        DebugReport.recordExits(app)
        until("the line") { lines() > before }
        val first = lines()
        // The same stop is written once.
        DebugReport.recordExits(app)
        shadowOf(Looper.getMainLooper()).idle()
        return first > before && lines() == first
    }

    // Fixes: Lyrics, music folders, pages and crash reports held back after the phone clock had been ahead
    // Fixes the kind (table): Lyrics, music folders, pages and crash reports held back after the phone clock had been ahead
    @Test fun whatWasNotedWhileTheClockWasAheadCountsAsOld() {
        val marks = listOf(
            "page" to ::pageIsAskedForAgain,
            "new pages" to ::newPagesAreKept,
            "lyrics" to ::lyricsAreAskedForAgain,
            "folder" to ::folderIsScannedAgain,
            "stops" to ::laterStopsAreLogged
        )
        assertEquals(marks.map { it.first to true }, marks.map { it.first to it.second() })
    }
}
