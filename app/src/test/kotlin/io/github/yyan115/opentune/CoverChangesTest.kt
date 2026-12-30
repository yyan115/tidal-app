package io.github.yyan115.opentune

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.data.CoverFiles
import io.github.yyan115.opentune.data.FolderCover
import io.github.yyan115.opentune.data.LocalFolder
import io.github.yyan115.opentune.data.LocalFolders
import io.github.yyan115.opentune.playback.SavedQueueFiles
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The pictures of the folders of own files follow the files of the phone. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CoverChangesTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val storage = FakeStorage.install(app)
    private val artwork = File(app.filesDir, "artwork")
    private lateinit var folder: LocalFolder

    @Before fun addTheFolder() {
        artwork.deleteRecursively()
        folder = app.library.addFolder("${storage.tree}", "Music")
        val _ = storage.put("Song.wav", SongFiles.wav(16, 48_000, 4_800) { it })
    }

    private fun picture(size: Int) = ByteArray(size) { (it % 251).toByte() }

    private fun scan() = runBlocking {
        app.folders.rescan(folder)
        val state = withTimeout(30_000) {
            app.folders.scans.first { it[folder.id]?.running != true }
        }[folder.id]
        assertEquals(null, state)
    }

    /** The bytes of the picture that the song has. */
    private fun shown(): ByteArray {
        val song = app.library.localTracks().single()
        return File(checkNotNull(Uri.parse(song.artwork).path)).readBytes()
    }

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun aNewPictureOfAFolderIsShownAfterTheNextScan() {
        val _ = storage.put("cover.jpg", picture(3_000))
        scan()
        assertArrayEquals(picture(3_000), shown())
        val _ = storage.put("cover.jpg", picture(2_000))
        scan()
        assertArrayEquals(picture(2_000), shown())
        assertEquals("The picture of before is kept", 1, artwork.list()?.size)
    }

    // Fixes the kind (table): Changed or half-written covers of own files staying wrong
    @Test fun noPictureStaysOldOrCutShort() {
        val cover = storage.put("cover.jpg", picture(3_000))
        // A copy that a version of before left cut, under the name that it gave it.
        val cases = mapOf<String, () -> Unit>(
            "a cut copy" to { earlierCopyOf(cover).writeBytes(picture(100)) },
            "a picture that changed" to {
                val _ = storage.put("cover.jpg", picture(4_000))
            },
            "a picture that changed again" to {
                val _ = storage.put("cover.jpg", picture(500))
            }
        )
        val expected = listOf(3_000, 4_000, 500)
        for ((row, size) in cases.entries.zip(expected)) {
            row.value()
            scan()
            assertArrayEquals(row.key, picture(size), shown())
        }
    }

    /** Where an earlier version kept the copy of the picture [cover], named after its address. */
    private fun earlierCopyOf(cover: Uri): File {
        val hex = MessageDigest.getInstance("SHA-256")
            .digest(DocumentKey.of("$cover").toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        artwork.mkdirs()
        return File(artwork, "cover_$hex.jpg")
    }

    private fun notes() = app.getSharedPreferences("folder_pictures", Context.MODE_PRIVATE)

    /** Gives the song the copy [file], as a library of an earlier version holds it. */
    private fun asAnEarlierVersionLeftIt(file: File) {
        val song = app.library.localTracks().single()
        app.library.save(song.copy(artwork = Uri.fromFile(file).toString()))
        // An earlier version kept no note of the pictures that a scan had seen.
        check(notes().edit().clear().commit())
    }

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun theFirstScanAfterAnUpdateKeepsACopyThatIsStillThePicture() {
        val cover = storage.put("cover.jpg", picture(3_000))
        scan()
        val earlier = earlierCopyOf(cover).apply { writeBytes(picture(3_000)) }
        asAnEarlierVersionLeftIt(earlier)
        storage.opened.clear()
        scan()
        assertEquals(Uri.fromFile(earlier).toString(), app.library.localTracks().single().artwork)
        assertEquals("The picture is not read", 0, storage.opened.count { it == "cover.jpg" })
        // A copy of the same size that is older than the picture is a copy of another one.
        earlier.writeBytes(ByteArray(3_000) { 7 })
        check(earlier.setLastModified(1_000_000_000_000))
        asAnEarlierVersionLeftIt(earlier)
        scan()
        assertArrayEquals("An older copy of the same size", picture(3_000), shown())
    }

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun aPictureThatIsTooLargeIsNotReadAtAll() {
        val _ = storage.put("cover.jpg", ByteArray(9 * 1024 * 1024))
        scan()
        scan()
        assertEquals(null, app.library.localTracks().single().artwork)
        assertEquals(0, storage.opened.count { it == "cover.jpg" })
    }

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun aPictureIsNeverWrittenUnderTheNameThatItIsReadBy() {
        val written = mutableListOf<String>()
        // The storage is full after the first part of the picture.
        val full = CoverFiles(app) { file, bytes ->
            written += file.name
            file.writeBytes(bytes.copyOf(100))
            throw IOException("No space left on device")
        }
        val cover = FolderCover(storage.put("cover.jpg", picture(3_000)), 1, 3_000)
        assertNull(full.ofFolder(cover))
        assertThrows(IOException::class.java) { val _ = full.ofSong(picture(2_000)) }
        assertEquals("Files that stay", emptyList<String>(), artwork.list().orEmpty().toList())
        val kept = listOf(CoverFiles(app).ofFolder(cover), CoverFiles(app).ofSong(picture(2_000)))
        assertEquals(
            "Writes under a name that a song reads",
            emptyList<String>(),
            written.filter { name -> kept.any { it!!.endsWith("/$name") } }
        )
        assertEquals(listOf(3_000L, 2_000L), kept.map { File(Uri.parse(it).path!!).length() })
    }

    /** The listener queues the song, and the app saves the queue. */
    private fun queueTheSong() {
        val record = JsonCodec.storeTrack(app.library.localTracks().single())
        val queue = QueueSnapshot(listOf(record), listOf(false), 0, 0, false, 0)
        check(SavedQueueFiles(app).newQueue(queue).commit())
    }

    /** The bytes of the picture that the queued song names. */
    private fun shownInTheQueue(): Long {
        val queue = SavedQueueFiles(app).values()["queue"] as String
        val song = JsonCodec.decodeTracks(queue).single()
        return File(checkNotNull(Uri.parse(song.artwork).path)).length()
    }

    // Fixes the kind (table): Changed or half-written covers of own files staying wrong
    @Test fun aSongInTheQueueKeepsAPictureWhenItsCopyIsReplaced() {
        val _ = storage.put("Album/Song.wav", SongFiles.wav(16, 48_000, 4_800) { it })
        storage.remove("Song.wav")
        val _ = storage.put("Album/cover.jpg", picture(3_000))
        scan()
        queueTheSong()
        val _ = storage.put("Album/cover.jpg", picture(2_000))
        scan()
        assertArrayEquals(picture(2_000), shown())
        assertEquals("After a new picture", 3_000L, shownInTheQueue())
        queueTheSong()
        // The copy has a new name after its folder was renamed, and the queue holds the old one.
        storage.move("Album", "Album old")
        scan()
        assertArrayEquals(picture(2_000), shown())
        assertEquals("After a renamed folder", 2_000L, shownInTheQueue())
    }

    /** Gives every picture a date from before this start of the app. */
    private fun fromAnEarlierStart() = artwork.listFiles().orEmpty().forEach {
        check(it.setLastModified(1_000_000_000_000))
    }

    /** The app starts again, and its first look for music is over. */
    private fun startAgain() {
        LocalFolders(app).rescanStale()
        assertTrue(AppThreads.awaitFree(30_000))
    }

    private fun pictures() = artwork.list().orEmpty().toSet()

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun theNextStartDeletesThePicturesThatNoSongAndNoQueueNames() {
        val _ = storage.put("cover.jpg", picture(3_000))
        scan()
        queueTheSong()
        val _ = storage.put("cover.jpg", picture(2_000))
        scan()
        val both = pictures()
        assertEquals(2, both.size)
        fromAnEarlierStart()
        startAgain()
        assertEquals("The queue names the old one", both, pictures())
        val empty = QueueSnapshot(emptyList(), emptyList(), 0, 0, false, 0)
        check(SavedQueueFiles(app).newQueue(empty).commit())
        startAgain()
        assertArrayEquals(picture(2_000), shown())
        val current = pictures()
        assertEquals("The queue has let go of the old one", 1, current.size)
        // An app that ended in the middle of a write, and one that ended before it stored the song.
        File(artwork, "cover_cut.jpg.part").writeBytes(picture(100))
        File(artwork, "embedded_unstored.jpg").writeBytes(picture(200))
        fromAnEarlierStart()
        startAgain()
        assertEquals("Left behind by an app that ended", current, pictures())
        File(artwork, "cover_running.jpg").writeBytes(picture(300))
        startAgain()
        assertEquals("Written after this start", current + "cover_running.jpg", pictures())
        // An import takes copies that lie there from an earlier start and has not stored its song.
        val cover = FolderCover(storage.put("other.jpg", picture(400)), 1, 400)
        val files = CoverFiles(app)
        fun take() = listOf(checkNotNull(files.ofFolder(cover)), files.ofSong(picture(500)))
        val left = take()
        fromAnEarlierStart()
        assertEquals(left, take())
        startAgain()
        assertEquals("The copies of the running import", left.size + current.size, pictures().size)
        // A song that cannot be read names a picture that nobody knows.
        app.library.writableDatabase.execSQL("INSERT INTO tracks (id, payload) VALUES ('1','{')")
        File(artwork, "cover_unknown.jpg").writeBytes(picture(100))
        fromAnEarlierStart()
        val all = pictures()
        startAgain()
        assertEquals("A song cannot be read", all, pictures())
    }

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun aPictureThatComesLaterOrBackIsShownAndAnUnchangedOneIsLeftAlone() {
        scan()
        assertEquals(null, app.library.localTracks().single().artwork)
        val _ = storage.put("cover.jpg", picture(3_000))
        scan()
        assertArrayEquals("A picture that is added later", picture(3_000), shown())
        scan()
        // By its name this picture comes first.
        val _ = storage.put("album.jpg", picture(2_000))
        scan()
        assertArrayEquals(picture(2_000), shown())
        storage.remove("album.jpg")
        scan()
        assertArrayEquals("The picture of the folder again", picture(3_000), shown())
        scan()
        // A picture that did not change is not compared with the songs again.
        val other = File(artwork, "cover_other.jpg").apply { writeBytes(picture(100)) }
        val song = app.library.localTracks().single()
        app.library.save(song.copy(artwork = Uri.fromFile(other).toString()))
        scan()
        assertEquals(Uri.fromFile(other).toString(), app.library.localTracks().single().artwork)
        app.folders.remove(folder.id)
        assertEquals("Notes of a removed folder", emptySet<String>(), notes().all.keys)
    }
}
