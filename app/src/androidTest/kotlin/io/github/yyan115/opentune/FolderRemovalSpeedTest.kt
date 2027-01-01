package io.github.yyan115.opentune

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Changes of thousands of songs at once: the removal of a folder, a scan that finds songs gone and
 * a scan after a rename. The library of the test is a file of its own, filled with the songs of one
 * folder, some songs that another folder shares, a file that was added by hand and a playlist, as a
 * library of a listener with a large collection is.
 */
@RunWith(AndroidJUnit4::class)
class FolderRemovalSpeedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "folder-removal-speed.db"
    private val artwork get() = File(context.filesDir, "artwork")
    private lateinit var store: LibraryStore

    @Before fun openAnEmptyLibrary() {
        context.deleteDatabase(name)
        store = LibraryStore(context, name)
    }

    @After fun closeIt() {
        store.close()
        context.deleteDatabase(name)
        artwork.listFiles { file -> file.name.startsWith("speed_") }?.forEach(File::delete)
    }

    private fun id(number: Int) = "local:speed-$number"

    /**
     * Puts [songs] songs of the folder `one` into the library. The first [shared] of them are in
     * the folder `two` as well, and the next [direct] were added by hand. Twelve songs share each
     * cover, and every tenth song is in the playlist.
     */
    private fun fill(songs: Int, shared: Int = 100, direct: Int = 10): String {
        artwork.mkdirs()
        val db = store.writableDatabase
        val one = store.addFolder("content://tree/one", "One")
        val two = store.addFolder("content://tree/two", "Two")
        db.beginTransaction()
        try {
            db.execSQL("INSERT INTO playlists VALUES ('local:speed-list','Playlist')")
            for (number in 0 until songs) {
                val cover = File(artwork, "speed_${number / 12}.jpg").also {
                    if (!it.exists()) it.writeBytes(byteArrayOf(1))
                }
                val track = Track(
                    id(number),
                    "Song $number",
                    "Artist ${number % 50}",
                    album = "Album ${number / 12}",
                    artwork = "file://${cover.path}",
                    localUri = "content://documents/tree/one/document/$number",
                    durationMs = 200_000,
                    fileSize = 1_000_000L + number,
                    fileName = "$number.flac"
                )
                db.insert(
                    "tracks",
                    null,
                    ContentValues().apply {
                        put("id", track.id)
                        put("payload", JsonCodec.storeTrack(track))
                    }
                )
                db.insert(
                    "local_sources",
                    null,
                    ContentValues().apply {
                        put("key", "documents|one/$number")
                        put("track_id", track.id)
                        put("size", track.fileSize)
                        put("direct", if (number in shared until shared + direct) 1 else 0)
                    }
                )
                db.insert(
                    "folder_tracks",
                    null,
                    ContentValues().apply {
                        put("folder_id", one.id)
                        put("track_id", track.id)
                    }
                )
                if (number < shared) {
                    db.insert(
                        "folder_tracks",
                        null,
                        ContentValues().apply {
                            put("folder_id", two.id)
                            put("track_id", track.id)
                        }
                    )
                }
                if (number % 10 == 0) {
                    db.execSQL(
                        "INSERT INTO playlist_tracks VALUES ('local:speed-list',?,?)",
                        arrayOf<Any>(track.id, number)
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return one.id
    }

    private fun count(table: String) =
        store.readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            it.moveToFirst()
            it.getInt(0)
        }

    private fun count(table: String, where: String = "1") = store.readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM $table WHERE $where",
        null
    ).use {
        it.moveToFirst()
        it.getInt(0)
    }

    /** Adds songs of the service, which no folder holds, and rows of the playlist. */
    private fun addOtherSongs(count: Int, playlistRows: Int) {
        val db = store.writableDatabase
        db.beginTransaction()
        try {
            for (number in 0 until count) {
                val track = Track(
                    "${number + 100_000}",
                    "Other $number",
                    "Artist",
                    artwork = "https://resources.tidal.com/images/$number/640x640.jpg"
                )
                db.insert(
                    "tracks",
                    null,
                    ContentValues().apply {
                        put("id", track.id)
                        put("payload", JsonCodec.storeTrack(track))
                    }
                )
            }
            for (row in 0 until playlistRows) {
                db.execSQL(
                    "INSERT INTO playlist_tracks VALUES ('local:speed-list',?,?)",
                    arrayOf<Any>("other-$row", row + 1_000_000)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun renamed(number: Int) = "local:speed-renamed-$number"

    /**
     * Stores the files of the first [songs] songs once more, as a scan after a rename does, and
     * gives the songs that it stored.
     */
    private fun addRenamedFiles(songs: Int, folder: String): Map<String, Track> {
        val db = store.writableDatabase
        val stored = LinkedHashMap<String, Track>()
        store.atomically {
            for (number in 0 until songs) {
                val old = checkNotNull(store.get(id(number)))
                val track = old.copy(id = renamed(number), localUri = "${old.localUri}-renamed")
                stored[track.id] = track
                db.insert(
                    "tracks",
                    null,
                    ContentValues().apply {
                        put("id", track.id)
                        put("payload", JsonCodec.storeTrack(track))
                    }
                )
                db.insert(
                    "local_sources",
                    null,
                    ContentValues().apply {
                        put("key", "documents|renamed/$number")
                        put("track_id", track.id)
                        put("size", track.fileSize)
                    }
                )
                store.addToFolder(folder, track.id)
                // Each song was played twice.
                for (at in 0..1) {
                    db.execSQL(
                        "INSERT INTO plays (track_id, played_at, listened_ms) VALUES (?,?,1000)",
                        arrayOf<Any>(old.id, number * 2 + at)
                    )
                }
            }
        }
        return stored
    }

    // Fixes: Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun aScanAfterARenameOfAFolderHoldsNoReaderUpForLong() {
        val found = (0 until 9_000).map(::renamed).toSet()
        // The scan has the songs of the files that it read.
        var read = emptyMap<String, Track>()
        // The first hundred songs are in the other folder as well, so their new files are songs of
        // their own.
        assertQuickForEveryReader(
            "The scan",
            11_100,
            songs = 9_000,
            prepare = { read = addRenamedFiles(9_000, it) },
            times = TIMES_THE_WRITING_OF_A_MOVE
        ) { store.recordScan(it, found, fresh = read) }
        // Every other song kept its id, and with it its plays and its place in the playlist.
        assertEquals(100, count("tracks", "id LIKE '%renamed%'"))
        assertEquals(900, count("playlist_tracks", "track_id LIKE 'local:speed-%'"))
        assertEquals(18_000, count("plays", "track_id NOT LIKE '%renamed%'"))
    }

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun aNewPictureForThousandsOfSongsIsStoredQuickly() {
        val picture = File(artwork, "speed_new.jpg")
        val pictures = (0 until 9_000).associate { id(it) to "file://${picture.path}" }
        assertQuickForEveryReader(
            "The change of pictures",
            11_000,
            songs = 9_000,
            prepare = { picture.writeBytes(byteArrayOf(2)) },
            times = TIMES_THE_WRITING_OF_A_MOVE
        ) { store.changeArtwork(pictures) }
        // The pictures that no song uses any more are deleted.
        assertEquals(
            listOf(picture.name),
            artwork.listFiles { file -> file.name.startsWith("speed_") }!!.map { it.name }
        )
    }

    // Fixes: Slow removal of a folder with thousands of songs
    @Test fun aFolderOfTenThousandSongsIsRemovedQuicklyAndNoReaderWaitsLong() {
        assertQuickForEveryReader("The removal", 2_110) { store.removeFolder(it) }
    }

    // Fixes: Library blocked after a scan that found thousands of songs gone
    @Test fun aScanThatFindsNineThousandSongsGoneHoldsNoReaderUp() {
        // The scan finds the first thousand of the folder. The other folder and the listener keep
        // some of the rest.
        val found = (0 until 1_000).map(::id).toSet()
        assertQuickForEveryReader("The scan", 3_000) { store.recordScan(it, found) }
    }

    /**
     * Fails when [change] or a reader beside it takes long in each of three measurements, every one
     * with a new library. A pause of the machine makes one of them long, and a slow way of the app
     * makes all of them long. The parameters are those of [slowness].
     */
    private fun assertQuickForEveryReader(
        what: String,
        stay: Int,
        songs: Int = 10_000,
        prepare: (String) -> Unit = {},
        times: Int = TIMES_THE_WRITING,
        change: (String) -> Unit
    ) {
        val slow = mutableListOf<String>()
        repeat(MEASUREMENTS) { done ->
            if (done > 0) {
                closeIt()
                openAnEmptyLibrary()
            }
            slow += slowness(what, stay, songs, prepare, times, change) ?: return
        }
        fail(slow.joinToString("\n"))
    }

    /**
     * Fills a folder of ten thousand songs beside other songs, runs [change] on it while another
     * reader reads, and says what took long, or null. [stay] songs are left afterwards. The folder
     * holds [songs] songs, and [prepare] adds to it before the change.
     */
    private fun slowness(
        what: String,
        stay: Int,
        songs: Int,
        prepare: (String) -> Unit,
        times: Int,
        change: (String) -> Unit
    ): String? {
        val writing = System.nanoTime()
        val folder = fill(songs)
        val written = (System.nanoTime() - writing) / 1_000_000
        addOtherSongs(2_000, 5_000)
        prepare(folder)
        val reading = CountDownLatch(1)
        val done = AtomicBoolean(false)
        var longest = 0L
        // Another reader of the library, as the screens are, asks for a song again and again. A
        // read that has to wait for the removal takes as long as the removal.
        val reader = Thread {
            reading.countDown()
            while (!done.get()) {
                val start = System.nanoTime()
                val _ = store.get(id(0))
                longest = maxOf(longest, (System.nanoTime() - start) / 1_000_000)
            }
        }
        reader.start()
        reading.await()
        val start = System.nanoTime()
        change(folder)
        val took = (System.nanoTime() - start) / 1_000_000
        done.set(true)
        reader.join()
        assertEquals("Songs that stay", stay, count("tracks"))
        val limit = written * times
        return when {
            took >= limit -> "$what took $took ms, and the writing $written ms"
            longest >= limit -> "A reader waited $longest ms, and the writing took $written ms"
            else -> null
        }
    }

    @Test fun theSongsOfOtherFoldersAndTheSongsAddedByHandStay() {
        val folder = fill(300, shared = 20, direct = 5)
        store.removeFolder(folder)
        assertEquals("The shared and the added songs stay", 25, count("tracks"))
        assertEquals(25, count("local_sources"))
        assertEquals("Only the rows of the other folder stay", 20, count("folder_tracks"))
        assertEquals(1, count("local_folders"))
        assertEquals(
            "The playlist keeps the songs that stay and loses the others",
            3,
            count("playlist_tracks")
        )
        // Twelve songs share a cover, so the 25 songs that stay use the covers 0, 1 and 2.
        assertEquals(
            listOf("speed_0.jpg", "speed_1.jpg", "speed_2.jpg"),
            artwork.listFiles { file -> file.name.startsWith("speed_") }!!.map { it.name }.sorted()
        )
    }

    private companion object {
        const val MEASUREMENTS = 3

        /**
         * The limit follows the machine: the time that it needed to write the same songs. The
         * removal takes a third to three quarters of that, on fast and on slow machines.
         */
        const val TIMES_THE_WRITING = 2

        /**
         * A move of thousands of songs takes one to two times the writing, on fast and on slow
         * machines. One that is three times as slow is over this limit, and one that moves a song
         * after the other takes more than twenty times as long.
         */
        const val TIMES_THE_WRITING_OF_A_MOVE = 3
    }
}
