package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.UnsavedFiles
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.StorageVolumeBuilder
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * A download leaves the library only when its file is gone for good. A storage that is away, such
 * as a memory card that was taken out, gives the same errors for each of its files as a storage
 * that lost them, and its downloads stay. The rows hold what each kind of storage can answer.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadStorageAwayTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    /** What a storage answers when the app asks for a folder or for a file of it. */
    private enum class Answer {
        THE_FILE,
        OTHER_FILES,
        NO_FILES,

        /** The provider has read a part of the folder, as from a server. */
        A_PART,

        /** No answer at all, which is how a provider says that it does not find the folder. */
        NOTHING,

        /** The error of a folder on a card that is not there. */
        NO_ROOT,

        /** The error of a folder that the app may not open any more. */
        NO_ACCESS
    }

    private data class Row(
        val folder: String,
        val state: String,
        val answer: Answer,
        val stays: Boolean,

        /** Whether the folder is there by its path. */
        val there: Boolean = true
    ) {
        val name get() = "$folder, $state, $answer${if (there) "" else ", deleted"}"
    }

    private val rows = listOf(
        Row(MAIN, Environment.MEDIA_MOUNTED, Answer.THE_FILE, stays = true),
        Row(MAIN, Environment.MEDIA_MOUNTED, Answer.OTHER_FILES, stays = false),
        Row(MAIN, Environment.MEDIA_MOUNTED, Answer.NO_FILES, stays = false),
        Row(MAIN, Environment.MEDIA_MOUNTED, Answer.NOTHING, stays = true),
        Row(MAIN, Environment.MEDIA_MOUNTED, Answer.NOTHING, stays = false, there = false),
        // The listener took the access to the folder back, or deleted it in the app for files,
        // which takes the access away as well.
        Row(MAIN, Environment.MEDIA_MOUNTED, Answer.NO_ACCESS, stays = true),
        Row(MAIN, Environment.MEDIA_MOUNTED, Answer.NO_ACCESS, stays = false, there = false),
        // A card can be taken out, and Android makes it ready some time after a restart.
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.THE_FILE, stays = true),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.OTHER_FILES, stays = false),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.NO_FILES, stays = false),
        Row(CARD, Environment.MEDIA_MOUNTED_READ_ONLY, Answer.OTHER_FILES, stays = false),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.NOTHING, stays = true),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.NO_ROOT, stays = true),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.NO_ACCESS, stays = true),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.NOTHING, stays = false, there = false),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.NO_ROOT, stays = false, there = false),
        Row(CARD, Environment.MEDIA_MOUNTED, Answer.NO_ACCESS, stays = false, there = false),
        // The folders of a card that is not there have no path either.
        Row(CARD, Environment.MEDIA_UNMOUNTED, Answer.NO_ACCESS, stays = true, there = false),
        Row(CARD, Environment.MEDIA_EJECTING, Answer.NO_ROOT, stays = true, there = false),
        Row(CARD, NOT_LISTED, Answer.NO_ACCESS, stays = true, there = false),
        Row(CARD, Environment.MEDIA_CHECKING, Answer.NO_ROOT, stays = true),
        Row(CARD, Environment.MEDIA_EJECTING, Answer.NO_FILES, stays = true),
        Row(CARD, Environment.MEDIA_UNMOUNTED, Answer.NO_FILES, stays = true),
        Row(CARD, Environment.MEDIA_UNMOUNTED, Answer.NOTHING, stays = true),
        Row(CARD, Environment.MEDIA_BAD_REMOVAL, Answer.NO_ROOT, stays = true),
        Row(CARD, NOT_LISTED, Answer.NO_FILES, stays = true),
        Row(CARD, NOT_LISTED, Answer.NO_ROOT, stays = true),
        Row(CARD, NOT_LISTED, Answer.NOTHING, stays = true),
        // Nobody can say whether the files of a server are there while it does not answer.
        Row(SERVER, NOT_LISTED, Answer.THE_FILE, stays = true),
        Row(SERVER, NOT_LISTED, Answer.OTHER_FILES, stays = false),
        Row(SERVER, NOT_LISTED, Answer.A_PART, stays = true),
        Row(SERVER, NOT_LISTED, Answer.NO_FILES, stays = true),
        Row(SERVER, NOT_LISTED, Answer.NOTHING, stays = true),
        Row(SERVER, NOT_LISTED, Answer.NO_ROOT, stays = true)
    )

    /** The storages of the rows. A folder is named by the number of its row. */
    class Storage : ContentProvider() {
        lateinit var answerOf: (Uri) -> Enum<*>
        lateinit var audio: File

        override fun onCreate() = true

        private fun refuse(uri: Uri): Answer = when (val answer = answerOf(uri) as Answer) {
            Answer.NO_ROOT -> throw IllegalArgumentException("No root for the card")
            Answer.NO_ACCESS -> throw SecurityException("No access to the folder")
            else -> answer
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (refuse(uri) != Answer.THE_FILE) throw FileNotFoundException("Missing file")
            return ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun query(
            uri: Uri,
            columns: Array<String>?,
            where: String?,
            with: Array<String>?,
            order: String?
        ): Cursor? {
            val answer = refuse(uri)
            if (answer == Answer.NOTHING) return null
            val folder = DocumentsContract.getTreeDocumentId(uri)
            val files = when (answer) {
                Answer.THE_FILE -> listOf("$folder/song.flac", "$folder/other.flac")
                Answer.OTHER_FILES, Answer.A_PART -> listOf("$folder/other.flac")
                else -> emptyList()
            }
            return MatrixCursor(columns!!).apply {
                files.forEach { addRow(columns.map { _ -> it }) }
                if (answer == Answer.A_PART) {
                    extras = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }
                }
            }
        }

        override fun call(method: String, argument: String?, extras: Bundle?): Bundle {
            @Suppress("DEPRECATION")
            val uri = extras!!.getParcelable<Uri>("uri")!!
            if (refuse(uri) == Answer.THE_FILE) return Bundle()
            // A provider of documents wraps this error for its way to the app.
            throw ReflectionHelpers.callConstructor(
                Class.forName("android.os.ParcelableException"),
                ClassParameter.from(Throwable::class.java, FileNotFoundException("Missing file"))
            ) as RuntimeException
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, with: Array<String>?) = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            where: String?,
            with: Array<String>?
        ) = 0
    }

    /** The answers of the rows, which a test can change. */
    private val answers = rows.map { it.answer }.toTypedArray()

    private fun numberOf(uri: Uri) =
        DocumentsContract.getTreeDocumentId(uri).substringAfterLast('-').toInt()

    // Each card is a volume of its own, so that every row has the state that it names.
    private fun volume(number: Int) = "%04X-0000".format(number + 1)

    private fun treeOf(number: Int): Uri = when (rows[number].folder) {
        MAIN -> DocumentsContract.buildTreeDocumentUri(EXTERNAL, "primary:Picked-$number")
        CARD -> DocumentsContract.buildTreeDocumentUri(EXTERNAL, "${volume(number)}:Picked-$number")
        else -> DocumentsContract.buildTreeDocumentUri("server.documents", "Picked-$number")
    }

    private fun fileOf(number: Int): Uri = treeOf(number).let {
        DocumentsContract.buildDocumentUriUsingTree(
            it,
            "${DocumentsContract.getTreeDocumentId(it)}/song.flac"
        )
    }

    private fun songOf(number: Int) = Track(
        "28000${number.toString().padStart(2, '0')}",
        "Song $number",
        "Card Artist",
        localUri = fileOf(number).toString(),
        quality = "FLAC",
        addedAt = 1_700_000_000_000L + number
    )

    // The download that was saved first is looked at last, because the newest ones come first. Its
    // file is gone for sure, so when it has left the library, the start of the app has looked at
    // every download.
    private val last = Track(
        "2800099",
        "Last",
        "Card Artist",
        localUri = Uri.fromFile(File(app.filesDir, "downloads/last.flac")).toString(),
        addedAt = 1L
    )

    private fun saveAll() {
        (listOf(last) + rows.indices.map(::songOf)).forEach {
            app.library.saveDownload(it, "key-${it.id}")
        }
    }

    /** The folder that holds the cards. */
    private val cards = File(app.filesDir, "cards")

    /** The place of the volume of a row by its path. */
    private fun rootOf(number: Int) = if (rows[number].folder == MAIN) {
        Environment.getExternalStorageDirectory()
    } else {
        File(cards, volume(number))
    }

    private fun setVolume(number: Int, state: String) {
        val storage = app.getSystemService(StorageManager::class.java)
        val folder = File("/storage/${volume(number)}")
        shadowOf(storage).addStorageVolume(
            StorageVolumeBuilder(volume(number), folder, "Card", Process.myUserHandle(), state)
                .setFsUuid(volume(number)).setIsRemovable(true).build()
        )
    }

    @Before fun plugTheStoragesIn() {
        val storage = app.getSystemService(StorageManager::class.java)
        shadowOf(storage).resetStorageVolumeList()
        shadowOf(storage).addStorageVolume(
            StorageVolumeBuilder(
                "main",
                File("/storage/emulated/0"),
                "Main",
                Process.myUserHandle(),
                Environment.MEDIA_MOUNTED
            ).setIsPrimary(true).build()
        )
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
        ShadowEnvironment.setExternalStorageState(app.filesDir, Environment.MEDIA_UNKNOWN)
        val names = listOf(EXTERNAL, "server.documents")
        val provider = Robolectric.buildContentProvider(Storage::class.java)
            .create(ProviderInfo().apply { authority = names.joinToString(";") }).get()
        provider.audio = File(app.filesDir, "song.flac").apply { writeText("audio") }
        // The list of the music is not ready in the tests that do not put another one in its place.
        provider.answerOf = {
            if (it.authority == MUSIC) Answer.NO_ROOT else answers[numberOf(it)]
        }
        ShadowContentResolver.registerProviderInternal(MUSIC, provider)
        names.forEach {
            ShadowContentResolver.registerProviderInternal(it, provider)
            // Android knows a provider of documents by its intent filter.
            val component = ComponentName(app.packageName, it)
            val packages = shadowOf(app.packageManager)
            packages.addProviderIfNotPresent(component).authority = it
            packages.addIntentFilterForProvider(
                component,
                IntentFilter(DocumentsContract.PROVIDER_INTERFACE)
            )
        }
        // The code before the fix has no place for the cards, and its fault shows all the same.
        app.downloadFiles.javaClass.declaredFields.firstOrNull { it.name == "gone" }?.let {
            val gone = ReflectionHelpers.getField<Any>(app.downloadFiles, it.name)
            ReflectionHelpers.setField(gone, "cards", cards)
        }
        rows.forEachIndexed { number, row ->
            rootOf(number).mkdirs()
            if (row.folder == CARD && row.state != NOT_LISTED) setVolume(number, row.state)
            if (row.there) File(rootOf(number), "Picked-$number").mkdirs()
            // The app was given each folder, and lost the access to some of them.
            if (row.answer != Answer.NO_ACCESS) {
                app.contentResolver.takePersistableUriPermission(
                    treeOf(number),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    /** Opens the app and waits until it has looked at each download. */
    private fun start() {
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        val models = ViewModelStore()
        models.put("model", MainViewModel(app))
        val end = System.nanoTime() + 30_000_000_000L
        while (app.library.get(last.id)?.onDevice == true) {
            assertTrue("The start did not look at the downloads", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        models.clear()
    }

    private fun stays(number: Int) = app.library.get(songOf(number).id)?.onDevice == true

    /** The rows whose download did not end as the row says. */
    private fun wrong() = rows.indices.filter { stays(it) != rows[it].stays }.map {
        "${rows[it].name}: ${if (stays(it)) "still a download" else "forgotten"}"
    }

    // Fixes: Downloads on a memory card lost from the library when the card was away
    // Fixes the kind (table): Downloads on a memory card lost from the library when the card was away
    @Test fun aStartOfTheAppForgetsOnlyTheDownloadsWhoseFileIsGone() {
        saveAll()
        start()
        assertEquals(emptyList<String>(), wrong())
    }

    // Fixes: Downloads on a memory card lost from the library when the card was away
    @Test fun aSongThatIsPlayedForgetsItsDownloadOnlyWhenTheFileIsGone() {
        saveAll()
        app.settings.update { it.copy(offline = true) }
        for (number in rows.indices) {
            val play = { runBlocking { app.sources.resolve(songOf(number)) } }
            if (rows[number].answer == Answer.THE_FILE) {
                assertEquals(fileOf(number), play().localConfiguration?.uri)
            } else {
                val refused = assertThrows(rows[number].name, ServiceException::class.java) {
                    val _ = play()
                }
                assertEquals(Problem.NOT_AVAILABLE_OFFLINE, refused.problem)
            }
        }
        assertEquals(emptyList<String>(), wrong())
    }

    // Fixes: Downloads on a memory card lost from the library when the card was away
    @Test fun theDownloadsOfACardPlayAgainWhenTheCardIsBack() {
        saveAll()
        start()
        app.settings.update { it.copy(offline = true) }
        for (number in rows.indices.filter { rows[it].folder == CARD && rows[it].stays }) {
            answers[number] = Answer.THE_FILE
            val item = runBlocking { app.sources.resolve(songOf(number).copy(localUri = null)) }
            assertEquals(rows[number].name, fileOf(number), item.localConfiguration?.uri)
        }
    }

    /** Plays the downloads in offline mode and gives the ones that are downloads after it. */
    private fun downloadsAfterPlaying(songs: List<Track>): List<Track> {
        songs.forEach { app.library.saveDownload(it, "key-${it.id}") }
        app.settings.update { it.copy(offline = true) }
        songs.forEach {
            assertThrows(ServiceException::class.java) {
                val _ = runBlocking { app.sources.resolve(it) }
            }
        }
        return songs.filter { app.library.get(it.id)?.onDevice == true }
    }

    // Fixes: Downloads on a memory card lost from the library when the card was away
    @Test fun theMusicFolderAndAFolderByItsPathAreAskedInTheSameWay() {
        val music =
            last.copy(id = "2800100", localUri = "content://media/external_primary/audio/media/7")
        val path =
            last.copy(id = "2800101", localUri = "file:///storage/1234-ABCD/Music/song.flac")
        val card = File("/storage/1234-ABCD")
        for (away in listOf(Environment.MEDIA_UNMOUNTED, Environment.MEDIA_REMOVED)) {
            ShadowEnvironment.setExternalStorageState(away)
            ShadowEnvironment.setExternalStorageState(card, away)
            assertEquals(away, listOf(music, path), downloadsAfterPlaying(listOf(music, path)))
        }
        // Android has the storage, and its list of the music is not ready yet.
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
        ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_MOUNTED)
        assertEquals(listOf(music), downloadsAfterPlaying(listOf(music, path)))
        // The list is ready, and it does not hold the song.
        val _ = FakeStorage.install(app)
        assertEquals(emptyList<Track>(), downloadsAfterPlaying(listOf(music, path)))
    }

    // Fixes: Downloads on a memory card lost from the library when the card was away
    @Test fun aFolderThatIsThereByItsPathIsNotDeletedWhenItsProviderDoesNotKnowItYet() {
        // An answer without a file, a folder without a provider and one without access.
        val answers = setOf(Answer.NOTHING, Answer.NO_ROOT, Answer.NO_ACCESS)
        for (number in rows.indices.filter {
            rows[it].answer in answers && rows[it].there && rows[it].folder != SERVER &&
                rows[it].state == Environment.MEDIA_MOUNTED
        }) {
            val song = listOf(songOf(number))
            val folder = File(rootOf(number), "Picked-$number")
            assertEquals(rows[number].name, song, downloadsAfterPlaying(song))
            assertTrue(folder.delete())
            assertEquals(rows[number].name, emptyList<Track>(), downloadsAfterPlaying(song))
        }
    }

    @Test fun aPathThatTheAppMayNotLookAtProvesNothing() {
        val answers = setOf(Answer.NOTHING, Answer.NO_ROOT, Answer.NO_ACCESS)
        for (number in rows.indices.filter {
            rows[it].answer in answers && rows[it].there && rows[it].folder != SERVER &&
                rows[it].state == Environment.MEDIA_MOUNTED
        }) {
            val song = listOf(songOf(number))
            // The volume is there, and nobody may look into it.
            assertTrue(rootOf(number).setExecutable(false))
            try {
                assertEquals(rows[number].name, song, downloadsAfterPlaying(song))
            } finally {
                assertTrue(rootOf(number).setExecutable(true))
            }
        }
    }

    @Test fun aVolumeWhosePathIsNotThereProvesNothingAboutItsFolders() {
        val number = rows.indexOfFirst {
            it.folder == CARD && it.answer == Answer.NO_ROOT && !it.there && !it.stays
        }
        val song = listOf(songOf(number))
        assertTrue(rootOf(number).delete())
        assertEquals(song, downloadsAfterPlaying(song))
        assertTrue(rootOf(number).mkdirs())
        assertEquals(emptyList<Track>(), downloadsAfterPlaying(song))
    }

    @Test fun theNoteOfAFileOnAStorageThatIsAwayStaysForTheNextStart() {
        val notes = app.downloads.unsaved
        for (number in rows.indices) {
            val entry = UnsavedFiles.Entry(songOf(number).id, fileOf(number).toString())
            notes.add(entry)
            notes.discard(entry)
            // A file that is there is removed, and one that is gone needs no note.
            val kept = rows[number].stays && rows[number].answer != Answer.THE_FILE
            assertEquals(rows[number].name, kept, entry in notes.entries())
        }
    }

    private companion object {
        const val MUSIC = "media"
        const val EXTERNAL = "com.android.externalstorage.documents"
        const val MAIN = "a folder of the main storage"
        const val CARD = "a folder of a card"
        const val SERVER = "a folder of a server"
        const val NOT_LISTED = "not listed by Android"
    }
}
