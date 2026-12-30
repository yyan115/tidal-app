package io.github.yyan115.opentune

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteFullException
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The storage of a device as a download sees it: the music folder of Android and a folder that the
 * listener picked. Its files lie in the folder of the app, so that a copy of that folder holds them
 * too. It names each call to [step] before it answers and after it, and it refuses every write
 * while it is [full].
 */
class FakeStorage : ContentProvider() {
    /** A file with its address. A [hidden] one is not whole, and no other app sees it as a song. */
    class Stored(val uri: String, val name: String, val bytes: ByteArray, val hidden: Boolean)

    @Volatile var step: (String) -> Unit = {}

    @Volatile var full = false

    /** Whether the storage is away, as a memory card that was taken out. */
    @Volatile var away = false

    /** Whether Android keeps a file hidden although the app says that it is whole. */
    @Volatile var hides = false

    /** Whether the picked folder can give a file another name. Some providers cannot. */
    @Volatile var renames = true

    /** What a file answers in place of its content, such as the error of a card that is away. */
    @Volatile var refusal: Exception? = null

    /** Runs before a file is opened, with its name. A test can hold a reading there. */
    @Volatile var beforeOpen: (String) -> Unit = {}

    /** The name of each file that was opened, once for each time. */
    val opened = CopyOnWriteArrayList<String>()

    private val music get() = File(context!!.filesDir, "storage/music")
    private val picked get() = File(context!!.filesDir, "storage/picked")
    private val documents get() = "${context!!.packageName}.testdocuments"
    private val numbers = AtomicLong()

    /** The address of the picked folder, as the setting holds it. */
    val tree: Uri get() = DocumentsContract.buildTreeDocumentUri(documents, ROOT)

    private fun document(name: String) =
        DocumentsContract.buildDocumentUriUsingTree(tree, "$ROOT/$name")

    private fun ofDocument(uri: Uri) =
        File(picked, DocumentsContract.getDocumentId(uri).removePrefix("$ROOT/"))

    private fun ofMusic(uri: Uri) = File(music, "${ContentUris.parseId(uri)}")

    /** Every file of both folders. */
    fun files(): List<Stored> = music.listFiles().orEmpty().map { row ->
        Stored(
            "$MUSIC/${row.name}",
            File(row, "name").readText(),
            File(row, "data").readBytes(),
            File(row, "pending").exists()
        )
    } + picked.listFiles().orEmpty().map {
        Stored(document(it.name).toString(), it.name, it.readBytes(), it.name.startsWith("."))
    }

    /**
     * Puts a file into the picked folder and gives its address. [name] can name folders before the
     * file, as in Album/Song.wav.
     */
    fun put(name: String, bytes: ByteArray): Uri {
        File(picked, name).apply { parentFile?.mkdirs() }.writeBytes(bytes)
        return document(name)
    }

    /** Renames or moves a file or a folder of the picked folder, as a file manager does. */
    fun move(from: String, to: String) {
        val target = File(picked, to).apply { parentFile?.mkdirs() }
        check(File(picked, from).renameTo(target)) { "$from to $to" }
    }

    /** Copies a file as a file manager does that keeps the time of the file. */
    fun copy(from: String, to: String) {
        val source = File(picked, from)
        val target = File(picked, to).apply { parentFile?.mkdirs() }
        source.copyTo(target)
        check(target.setLastModified(source.lastModified())) { to }
    }

    /** Gives a file another time of change. */
    fun date(name: String, at: Long) = check(File(picked, name).setLastModified(at)) { name }

    /** Deletes a file of the picked folder. */
    fun remove(name: String) = check(File(picked, name).delete()) { name }

    fun clear() {
        full = false
        away = false
        hides = false
        File(context!!.filesDir, "storage").deleteRecursively()
        picked.mkdirs()
        music.mkdirs()
    }

    override fun onCreate() = true

    // The provider of documents wraps the error for its way to the app, and the one of the music
    // does not find its volume.
    private fun missing(uri: Uri): RuntimeException = if (uri.authority == documents) {
        ReflectionHelpers.callConstructor(
            Class.forName("android.os.ParcelableException"),
            ClassParameter.from(Throwable::class.java, FileNotFoundException("No root for $ROOT"))
        ) as RuntimeException
    } else {
        IllegalArgumentException("Volume external_primary not found")
    }

    private fun <T> answer(
        name: String,
        writes: Boolean = true,
        uri: Uri = tree,
        action: () -> T
    ): T {
        step("before $name")
        if (away) throw missing(uri)
        if (full && writes) throw SQLiteFullException("database or disk is full")
        return action().also { step("after $name") }
    }

    private inner class Output(file: File) : OutputStream() {
        private val output = FileOutputStream(file)

        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            step("before a write")
            if (away) throw IOException("write failed: EIO (I/O error)")
            if (full) throw IOException("write failed: ENOSPC (No space left on device)")
            output.write(bytes, offset, length)
        }

        override fun close() {
            output.close()
            step("after the last write")
        }
    }

    private fun opens(uri: Uri, file: File) = shadowOf(context!!.contentResolver)
        .registerOutputStreamSupplier(uri) {
            if (away) throw FileNotFoundException("No root for $uri")
            answer("the open") { Output(file) }
        }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (away) throw FileNotFoundException("No root for $uri")
        val file = if (uri.authority == documents) ofDocument(uri) else File(ofMusic(uri), "data")
        opened += file.name
        beforeOpen(file.name)
        refusal?.let { throw it }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = answer("the new row", uri = uri) {
        val made = Uri.parse("$MUSIC/${numbers.incrementAndGet()}")
        val row = ofMusic(made).apply { mkdirs() }
        File(row, "name").writeText(values!!.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        File(row, "data").createNewFile()
        File(row, "pending").createNewFile()
        opens(made, File(row, "data"))
        made
    }

    override fun update(uri: Uri, values: ContentValues?, where: String?, with: Array<String>?) =
        answer("the song is visible", uri = uri) {
            if (!hides && File(ofMusic(uri), "pending").delete()) 1 else 0
        }

    override fun delete(uri: Uri, where: String?, with: Array<String>?): Int =
        answer("a deletion", writes = false, uri = uri) {
            val file = if (uri.authority == documents) ofDocument(uri) else ofMusic(uri)
            if (file.deleteRecursively()) 1 else 0
        }

    override fun query(
        uri: Uri,
        columns: Array<String>?,
        where: String?,
        with: Array<String>?,
        order: String?
    ): Cursor? {
        if (!away) return rows(uri, columns!!)
        // A provider of documents answers with nothing.
        if (uri.authority == documents) return null
        throw missing(uri)
    }

    private fun flagsOf(uri: Uri) = when {
        DocumentsContract.isDocumentUri(context, uri) &&
            DocumentsContract.getDocumentId(uri) == ROOT -> Document.FLAG_DIR_SUPPORTS_CREATE

        renames -> Document.FLAG_SUPPORTS_RENAME

        else -> 0
    }

    private fun rows(uri: Uri, columns: Array<String>): Cursor = MatrixCursor(columns).apply {
        fun row(file: File, name: String, document: String = "$ROOT/$name") {
            val values = mapOf(
                MediaStore.MediaColumns._ID to file.name,
                Document.COLUMN_DOCUMENT_ID to document,
                Document.COLUMN_DISPLAY_NAME to name,
                Document.COLUMN_MIME_TYPE to
                    if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream",
                Document.COLUMN_SIZE to file.length(),
                Document.COLUMN_LAST_MODIFIED to file.lastModified(),
                Document.COLUMN_FLAGS to flagsOf(uri)
            )
            addRow(columns.map(values::getValue))
        }
        when {
            uri.authority == documents && uri.lastPathSegment == "children" -> {
                val parent = DocumentsContract.getDocumentId(uri)
                File(picked, parent.removePrefix(ROOT)).listFiles().orEmpty()
                    .forEach { row(it, it.name, "$parent/${it.name}") }
            }

            uri.authority == documents -> ofDocument(uri).let { row(it, it.name) }

            uri.lastPathSegment == "media" -> music.listFiles().orEmpty().filter {
                File(it, "pending").exists()
            }.forEach { row(it, File(it, "name").readText()) }

            else -> ofMusic(uri).let { row(it, File(it, "name").readText()) }
        }
    }

    /** What Android asks a provider of documents to do. */
    override fun call(method: String, argument: String?, extras: Bundle?): Bundle {
        @Suppress("DEPRECATION")
        val uri = extras!!.getParcelable<Uri>("uri")!!
        val name = extras.getString(Document.COLUMN_DISPLAY_NAME).orEmpty()
        val made = when (method) {
            "android:createDocument" -> answer("the new document") {
                free(name).also {
                    it.createNewFile()
                    opens(document(it.name), it)
                }
            }

            "android:renameDocument" -> answer("the name of the song") {
                free(name).also { check(ofDocument(uri).renameTo(it)) }
            }

            else -> {
                delete(uri, null, null)
                return Bundle()
            }
        }
        return Bundle().apply { putParcelable("uri", document(made.name)) }
    }

    /** A name that is taken gets a number, as on a device. */
    private fun free(name: String): File = generateSequence(0) { it + 1 }.map { number ->
        val mark = if (number == 0) "" else " ($number)"
        File(picked, "${name.substringBeforeLast('.')}$mark.${name.substringAfterLast('.')}")
    }.first { !it.exists() }

    override fun getType(uri: Uri): String? = null

    companion object {
        private const val ROOT = "root"
        private const val MUSIC = "content://media/external_primary/audio/media"

        /** The storage in the place of the providers of the device. */
        fun install(app: OpenTuneApp): FakeStorage {
            val names = listOf("media", "${app.packageName}.testdocuments")
            val info = ProviderInfo().apply { authority = names.joinToString(";") }
            val storage =
                Robolectric.buildContentProvider(FakeStorage::class.java).create(info).get()
            names.forEach { ShadowContentResolver.registerProviderInternal(it, storage) }
            ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
            storage.clear()
            return storage
        }
    }
}
