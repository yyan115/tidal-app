package io.github.yyan115.opentune

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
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

private const val STORAGE = "com.android.externalstorage.documents"
private const val DOWNLOADS = "com.android.providers.downloads.documents"

/** A folder with the files [names], whose documents are named [folder], a slash and the name. */
class NamedFolder : ContentProvider() {
    var folder = ""
    val names = mutableListOf<String>()
    var opened = 0

    fun file(name: String) = File(context!!.filesDir, "named-folder-$name")

    fun put(name: String, bytes: ByteArray) {
        file(name).writeBytes(bytes)
        if (name !in names) names += name
    }

    override fun onCreate() = true

    override fun query(
        uri: Uri,
        columns: Array<String>?,
        where: String?,
        with: Array<String>?,
        order: String?
    ): Cursor = MatrixCursor(columns!!).apply {
        fun row(name: String) {
            val values = mapOf(
                Document.COLUMN_DOCUMENT_ID to "$folder/$name",
                Document.COLUMN_DISPLAY_NAME to name,
                Document.COLUMN_MIME_TYPE to "audio/x-wav",
                Document.COLUMN_SIZE to file(name).length(),
                Document.COLUMN_LAST_MODIFIED to file(name).lastModified(),
                Document.COLUMN_FLAGS to 0
            )
            addRow(columns.map { values[it] })
        }
        if (uri.lastPathSegment == "children") {
            names.forEach(::row)
        } else {
            row(DocumentsContract.getDocumentId(uri).substringAfterLast('/'))
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = DocumentsContract.getDocumentId(uri).substringAfterLast('/')
        opened++
        if (name !in names) throw FileNotFoundException(name)
        return ParcelFileDescriptor.open(file(name), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, where: String?, with: Array<String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, where: String?, with: Array<String>?) = 0
}

/**
 * Android 10 names the files of a folder below Downloads by their paths, and the folder Documents
 * "home".
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AndroidTenFoldersTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val library get() = app.library
    private val provider: NamedFolder by lazy {
        val info = ProviderInfo().apply { authority = "$STORAGE;$DOWNLOADS" }
        Robolectric.buildContentProvider(NamedFolder::class.java).create(info).get().also {
            ShadowContentResolver.registerProviderInternal(STORAGE, it)
            ShadowContentResolver.registerProviderInternal(DOWNLOADS, it)
        }
    }
    private val song = SongFiles.wav(16, 48_000, 480) { it }

    @Before fun plugTheMainStorageIn() {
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
    }

    private fun downloadsFolder(): Uri {
        provider.folder = "raw:/storage/emulated/0/Download/Music"
        provider.put("Song.wav", song)
        val tree = DocumentsContract.buildTreeDocumentUri(DOWNLOADS, provider.folder)
        val _ = library.addFolder("$tree", "Music")
        return tree
    }

    private fun scan() {
        app.folders.rescan(library.folders().single())
        assertTrue("The scan ends", AppThreads.awaitFree(30_000))
    }

    @Test fun anUnchangedFileBelowDownloadsIsNotReadAgain() {
        val _ = downloadsFolder()
        scan()
        assertEquals(1, library.localTracks().size)
        val opened = provider.opened
        scan()
        assertEquals("Files opened by the second scan", opened, provider.opened)
    }

    @Test fun aDownloadThatWasDeletedFromDocumentsIsGone() {
        provider.folder = "home:Music"
        provider.put("Kept.wav", song)
        val tree = DocumentsContract.buildTreeDocumentUri(STORAGE, provider.folder)
        val songs = listOf("Kept", "Deleted").map {
            val file = DocumentsContract.buildDocumentUriUsingTree(tree, "home:Music/$it.wav")
            Track("2700${it.length}", it, "Artist", localUri = "$file")
        }
        val gone = app.downloadFiles.gone.among(songs)
        assertEquals(listOf("Deleted"), gone.map { it.title })
    }
}
