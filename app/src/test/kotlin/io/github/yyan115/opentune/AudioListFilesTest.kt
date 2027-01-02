package io.github.yyan115.opentune

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LocalImporter
import io.github.yyan115.opentune.data.LocalSource
import io.github.yyan115.opentune.playback.SavedQueueFiles
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowContentResolver

private const val STORAGE = "com.android.externalstorage.documents"
private const val MEDIA = "com.android.providers.media.documents"
private const val DOWNLOADS = "com.android.providers.downloads.documents"

/**
 * A phone with songs in the folder Music, which the picker names by their place under its storage,
 * by a number under Audio and by a path under Downloads.
 */
class PickedPhone : ContentProvider() {
    private val directory get() = File(context!!.filesDir, "picked-phone").apply { mkdirs() }
    val names = mutableListOf<String>()

    /** The addresses that Android has taken the access away from. */
    private val closed = mutableSetOf<Uri>()

    fun put(name: String, bytes: ByteArray) {
        File(directory, name).writeBytes(bytes)
        names += name
    }

    /**
     * Writes the file [name] anew, as a copy from a computer or a tag editor does. The media store
     * gives the new file another number, and the access to [address], which named the old one,
     * ends.
     */
    fun replace(name: String, bytes: ByteArray, address: Uri) {
        File(directory, name).writeBytes(bytes)
        closed += address
    }

    /** Gives the access to [address] again, as for a file that has its number. */
    fun reopen(address: Uri) {
        closed -= address
    }

    private fun nameOf(uri: Uri): String {
        if (uri.authority == MediaStore.AUTHORITY) return names[uri.lastPathSegment!!.toInt()]
        val id = DocumentsContract.getDocumentId(uri)
        return if (uri.authority == MEDIA) {
            names[id.substringAfter(':').toInt()]
        } else {
            id.substringAfterLast('/')
        }
    }

    override fun onCreate() = true

    override fun query(
        uri: Uri,
        columns: Array<String>?,
        where: String?,
        with: Array<String>?,
        order: String?
    ): Cursor = MatrixCursor(columns!!).apply {
        fun row(name: String, id: String) {
            val file = File(directory, name)
            val values = mapOf(
                Document.COLUMN_DOCUMENT_ID to id,
                Document.COLUMN_DISPLAY_NAME to name,
                Document.COLUMN_MIME_TYPE to "audio/x-wav",
                Document.COLUMN_SIZE to file.length(),
                Document.COLUMN_LAST_MODIFIED to file.lastModified(),
                Document.COLUMN_FLAGS to 0,
                MediaStore.MediaColumns.VOLUME_NAME to "external_primary",
                MediaStore.MediaColumns.RELATIVE_PATH to "Music/"
            )
            addRow(columns.map(values::getValue))
        }
        if (uri.lastPathSegment == "children") {
            names.forEach { row(it, "primary:Music/$it") }
        } else if (uri.authority == STORAGE &&
            DocumentsContract.getDocumentId(uri) == "primary:Music"
        ) {
            row("Music", "primary:Music")
        } else {
            row(nameOf(uri), "")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (uri in closed) throw SecurityException("No access to $uri")
        return ParcelFileDescriptor.open(
            File(directory, nameOf(uri)),
            ParcelFileDescriptor.MODE_READ_ONLY
        )
    }

    override fun call(method: String, argument: String?, extras: Bundle?): Bundle {
        @Suppress("DEPRECATION")
        val uri = extras!!.getParcelable<Uri>("uri")!!
        val number = DocumentsContract.getDocumentId(uri).substringAfter(':')
        val media = Uri.parse("content://media/external/audio/media/$number")
        return Bundle().apply { putParcelable("uri", media) }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, where: String?, with: Array<String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, where: String?, with: Array<String>?) = 0

    companion object {
        fun install(): PickedPhone {
            val authorities = listOf(STORAGE, MEDIA, DOWNLOADS, MediaStore.AUTHORITY)
            val info = ProviderInfo().apply { authority = authorities.joinToString(";") }
            val phone = Robolectric.buildContentProvider(PickedPhone::class.java).create(info).get()
            authorities.forEach { ShadowContentResolver.registerProviderInternal(it, phone) }
            return phone
        }
    }
}

/** One file is one song, however the listener picked it. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AudioListFilesTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val signedIn = object : SessionStore {
        override fun read() = Session("token", "r", Long.MAX_VALUE, "42", "US")

        override fun write(session: Session) = Unit

        override fun clear() = Unit
    }
    private val library get() = app.library
    private val phone = PickedPhone.install()
    private val tree = DocumentsContract.buildTreeDocumentUri(STORAGE, "primary:Music")

    @Before fun addSongs() {
        (0 until 3).forEach {
            phone.put("Song $it.wav", SongFiles.wav(16, 48_000, 4_800 + 480 * it) { at -> at })
        }
    }

    private fun underAudio(number: Int) = DocumentsContract.buildDocumentUri(MEDIA, "audio:$number")

    private fun underDownloads(number: Int) = DocumentsContract.buildDocumentUri(
        DOWNLOADS,
        "raw:/storage/emulated/0/Music/${phone.names[number]}"
    )

    private fun underStorage(number: Int) =
        DocumentsContract.buildDocumentUri(STORAGE, "primary:Music/${phone.names[number]}")

    private fun add(address: Uri) = runBlocking { app.importer.import(address, direct = true) }

    private fun scan() {
        app.folders.rescanStale()
        assertTrue("The scan ends", AppThreads.awaitFree(30_000))
    }

    private fun titles() = library.localTracks().map { it.title }.sorted()

    private fun removeTheFolder() = library.folders().forEach {
        app.folders.remove(it.id)
    }

    // Fixes: File picked from the Audio list listed a second time
    @Test fun aFileFromTheAudioListAndItsMusicFolderAreOneSong() {
        val picked = add(underAudio(0))
        val _ = library.addFolder("$tree", "Music")
        scan()
        assertEquals(listOf("Song 0", "Song 1", "Song 2"), titles())
        val again = add(underAudio(1))
        assertEquals(listOf("Song 0", "Song 1", "Song 2"), titles())
        removeTheFolder()
        assertEquals("The files added by hand stay", setOf(picked.id, again.id), ids())
    }

    private fun ids() = library.localTracks().map { it.id }.toSet()

    // Fixes the kind (table): File picked from the Audio list listed a second time
    @Test fun everyWayOfPickingOneFileGivesOneSong() {
        val ways = listOf(::underAudio, ::underDownloads, ::underStorage)
        for ((first, second) in ways.flatMap { one -> ways.map { one to it } }) {
            val song = add(first(0))
            assertEquals("$first then $second", song.id, add(second(0)).id)
            assertEquals("$first then $second", listOf("Song 0"), titles())
            library.removeLocal(song.id)
        }
    }

    private fun opens(song: Track) = runCatching {
        app.contentResolver.openFileDescriptor(Uri.parse(song.localUri), "r")!!.close()
    }.isSuccess

    private fun songsThatCannotBeOpened() = library.localTracks().filterNot(::opens).map {
        it.title
    }

    @Test fun aPickedFileThatWasReplacedPlaysFromItsMusicFolder() {
        val ways = listOf<Pair<String, () -> Track>>(
            "picked now" to {
                val picked = add(underAudio(0))
                val _ = library.addFolder("$tree", "Music")
                scan()
                picked
            },
            "joined at the start" to {
                val old = storedByAnEarlierVersion()
                val _ = library.addFolder("$tree", "Music")
                scan()
                old
            }
        )
        val closedSongs = ways.map { (way, listed) ->
            val song = listed()
            // Another length, as a better copy of a song has.
            phone.replace("Song 0.wav", SongFiles.wav(16, 48_000, 9_600) { it }, underAudio(0))
            app.folders.rescan(library.folders().single())
            assertTrue("The scan ends", AppThreads.awaitFree(30_000))
            val playing = songsThatCannotBeOpened()
            assertTrue(way, library.get(song.id) != null)
            removeTheFolder()
            val afterTheFolder = songsThatCannotBeOpened()
            library.localTracks().forEach { library.removeLocal(it.id) }
            phone.reopen(underAudio(0))
            way to (playing + afterTheFolder)
        }
        assertEquals(ways.map { it.first to emptyList<String>() }, closedSongs)
    }

    @Test fun aDownloadThatIsPickedUnderAudioIsTheDownload() {
        val download = Track("23690", "Song 2", "Artist", localUri = "file:///d.wav")
        library.saveDownload(download, "$STORAGE|primary:Music/Song 2.wav")
        assertEquals(download.id, add(underAudio(2)).id)
    }

    /** A file that was picked under Audio, as 0.8.5 stored it: under its number. */
    private fun storedByAnEarlierVersion(): Track {
        val old = Track("local:old", "Song 0", "Artist", localUri = "${underAudio(0)}")
        library.save(old)
        library.recordSource(
            LocalSource("$MEDIA|audio:0", old.id, 0, 0, LocalImporter.VERSION, true)
        )
        return old
    }

    // Fixes: File picked from the Audio list listed a second time
    @Test fun aPickedCopyOfADownloadKeepsItsHeartAndPlays() {
        app.replaceTidal(TidalClient({ ClientIdentity("", "") }, signedIn, app.http))
        val download = Track("23690", "Song 0", "Artist", localUri = "file:///d.wav")
        library.saveDownload(download, "$STORAGE|primary:Music/Song 0.wav")
        val old = storedByAnEarlierVersion()
        val list = library.createPlaylist("Mix").id
        library.addToPlaylist(list, old)
        library.setFavorite(old, true)
        library.recordPlay(old, 90_000)
        scan()
        val joined = listOf(download.id)
        assertEquals(joined, library.playlistTracks(list).map { it.id })
        assertEquals(joined, library.favorites().map { it.id })
        assertEquals(joined, library.topTracks(0).map { it.track.id })
        // The account does not have the heart yet, so it waits to be sent, as after a tap.
        assertEquals(mapOf(download.id to true), library.pendingFavorites("42"))
        app.replaceTidal(null)
    }

    @Test fun theSongThatTheSavedQueueHoldsStaysWhenTwoAreJoined() {
        val old = storedByAnEarlierVersion()
        val _ = library.addFolder("$tree", "Music")
        app.folders.rescan(library.folders().single())
        assertTrue(AppThreads.awaitFree(30_000))
        val song = listOf(JsonCodec.storeTrack(old))
        val queue = QueueSnapshot(song, listOf(false), 0, 0, false, 0)
        assertTrue(SavedQueueFiles(app).newQueue(queue).commit())
        scan()
        assertEquals(listOf("Song 0", "Song 1", "Song 2"), titles())
        library.setFavorite(old, true)
        library.recordPlay(old, 90_000)
        assertEquals(listOf(old.id), library.favorites().map { it.id })
        assertEquals(listOf(old.id), library.topTracks(0).map { it.track.id })
        assertEquals(
            listOf(old.id),
            library.folderTrackIds(library.folders().single().id)
                .filter { library.get(it)?.title == "Song 0" }
        )
    }

    /** The records of 0.8.5 under Downloads move to the new names together with the others. */
    @Test fun aFileThatAnEarlierVersionAddedUnderDownloadsStaysOneSong() {
        val address = underDownloads(0)
        val old = Track("local:old", "Song 0", "Artist", localUri = "$address")
        library.save(old)
        // As 0.8.5 stored it: under its address, read by the importer of before.
        library.recordSource(
            LocalSource(DocumentKey.of("$address"), old.id, 0, 0, LocalImporter.VERSION - 1, true)
        )
        library.setFavorite(old, true)
        repeat(2) { start ->
            scan()
            assertEquals("Start $start", listOf(old.id), library.localTracks().map { it.id })
            assertEquals("Start $start", listOf(old.id), library.favorites().map { it.id })
            assertEquals(
                "Files that wait to be read again at start $start",
                emptyList<Track>(),
                library.outdatedFiles(LocalImporter.VERSION)
            )
        }
    }

    @Test fun aFileThatAnEarlierVersionListedTwiceIsJoinedAtTheNextStart() {
        val old = storedByAnEarlierVersion()
        val _ = library.addFolder("$tree", "Music")
        app.folders.rescan(library.folders().single())
        assertTrue(AppThreads.awaitFree(30_000))
        val list = library.createPlaylist("Mix").id
        library.addToPlaylist(list, old)
        assertEquals(4, titles().size)
        scan()
        assertEquals(listOf("Song 0", "Song 1", "Song 2"), titles())
        val kept = library.playlistTracks(list).single()
        assertEquals("Song 0", kept.title)
        assertEquals("${underAudio(0)}", kept.localUri)
    }
}
