package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/**
 * Takes out of the library what a test put into it, so that the next test finds the library as this
 * one found it. The device tests share one app, and a song that stays behind shows twice in a list
 * of a later test.
 */
@UnstableApi
class LibraryCleanup : ExternalResource() {
    private val library
        get() = (
            InstrumentationRegistry.getInstrumentation()
                .targetContext.applicationContext as OpenTuneApp
            ).library
    private var songs = emptySet<String>()
    private var playlists = emptySet<String>()

    private fun ids(table: String): Set<String> =
        library.readableDatabase.rawQuery("SELECT id FROM $table", null).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        }

    override fun before() {
        songs = ids("tracks")
        playlists = ids("playlists")
    }

    override fun after() {
        (ids("playlists") - playlists).forEach(library::deletePlaylist)
        (ids("tracks") - songs).forEach { id ->
            listOf("playlist_tracks", "local_sources", "folder_tracks", "download_files").forEach {
                library.writableDatabase.delete(it, "track_id=?", arrayOf(id))
            }
            library.writableDatabase.delete("tracks", "id=?", arrayOf(id))
        }
    }
}
