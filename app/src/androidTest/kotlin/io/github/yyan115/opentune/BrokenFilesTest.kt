package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Broken
import io.github.yyan115.opentune.core.Generated
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupException
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.ui.themeFor
import io.kotest.property.checkAll
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Files that the listener picks and that are damaged: a backup and a song. The app takes what it can read and refuses the rest, and it never stops. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BrokenFilesTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp

    /** What a backup changes. */
    private fun held() = Triple(
        app.settings.state.value,
        app.library.playlists().map {
            it.title to
                it.trackIds
        },
        app.library.exportPlays().map { it.track.id to it.playedAt }
    )

    private fun lastPlay() = app.library.readableDatabase.rawQuery(
        "SELECT COALESCE(MAX(rowid),0) FROM plays",
        null
    ).use {
        it.moveToFirst()
        it.getLong(0)
    }
    private fun removePlaysAfter(row: Long) =
        app.library.writableDatabase.delete("plays", "rowid>?", arrayOf("$row"))

    // Fixes: Parts of a damaged backup restored before the error message
    @Test fun aDamagedBackupIsRestoredOrChangesNothing() {
        val settings = app.settings.state.value
        val songs = (1..3).map {
            Track(
                "90771$it",
                "Backup $it",
                "Artist $it",
                "Album",
                "9",
                artwork = "https://example.com/$it.jpg",
                durationMs = 200_000,
                addedAt = 5
            )
        }
        val last = lastPlay()
        try {
            val playlist = app.library.createPlaylist("Damaged backup")
            songs.forEach { app.library.addToPlaylist(playlist.id, it) }
            songs.forEachIndexed { index, song ->
                app.library.recordPlay(
                    song,
                    90_000,
                    4_000_000_000_000L + index
                )
            }
            app.settings.update {
                it.copy(
                    equalizerLevels = listOf(100, -200, 0, 300, 400),
                    equalizerCustom = listOf(1, 2, 3, 4, 5)
                )
            }
            val whole = Broken.tree(BackupManager(app).toJson())
            app.library.deletePlaylist(playlist.id)
            removePlaysAfter(last)
            app.settings.update { settings }
            val playlists = app.library.playlists().map { it.id }.toSet()
            runBlocking {
                checkAll(Generated.onAndroid(250), Broken.answers(whole)) { text ->
                    val before = held()
                    try {
                        BackupManager(app).restore(JSONObject(text))
                        // A backup that was taken leaves settings that the app can work with and write again.
                        themeFor(app.settings.state.value.theme, false)
                        JSONObject(BackupManager(app).toJson().toString())
                    } catch (refused: Exception) {
                        if (refused !is JSONException &&
                            refused !is BackupException
                        ) {
                            throw AssertionError(
                                "${refused.javaClass.name} for ${text.take(1_500)}",
                                refused
                            )
                        }
                        assertEquals(
                            "A refused backup changed something: ${text.take(1_500)}",
                            before,
                            held()
                        )
                    } finally {
                        app.library.playlists().filter {
                            it.id !in playlists
                        }.forEach { app.library.deletePlaylist(it.id) }
                        removePlaysAfter(last)
                        app.settings.update { settings }
                    }
                }
            }
        } finally {
            removePlaysAfter(last)
            app.settings.update { settings }
        }
    }

    @Test fun aDamagedSongFileIsReadOrRefused() = runBlocking<Unit> {
        val whole = instrumentation.context.assets.open("night-walk.flac").use { it.readBytes() }
        val head = whole.copyOf(HEAD)
        val file = File(app.filesDir, "damaged-import.flac")
        try {
            checkAll(Generated.onAndroid(60), Broken.files(head)) { damaged ->
                file.outputStream().use {
                    it.write(damaged)
                    it.write(whole, HEAD, whole.size - HEAD)
                }
                try {
                    val track = app.importer.import(
                        Uri.fromFile(file),
                        modified = damaged.contentHashCode().toLong(),
                        size = file.length(),
                        direct = true
                    )
                    assertEquals(track.id, app.library.get(track.id)?.id)
                } catch (refused: Exception) {
                    // MediaMetadataRetriever of Android refuses a file with one of these.
                    val known =
                        refused is IOException || refused is IllegalArgumentException ||
                            refused.javaClass == RuntimeException::class.java
                    if (!known) {
                        throw AssertionError(
                            "${refused.javaClass.name}: ${refused.message}",
                            refused
                        )
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val HEAD = 9_000
    }
}
