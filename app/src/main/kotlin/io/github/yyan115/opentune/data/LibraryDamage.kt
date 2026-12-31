package io.github.yyan115.opentune.data

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** How the head of a database starts, and where it says the size of a page and their number. */
private const val MAGIC = "SQLite format 3"
private const val PAGE_SIZE_AT = 16L
private const val PAGE_COUNT_AT = 28L
private const val MAX_PAGE = 65_536
private const val UNSIGNED = 0xffffffffL

/** The files of the changes that are not in a database yet. */
private val CHANGES = listOf("-wal", "-journal")

/** A database is its file, its changes and the index of the changes, which SQLite makes anew. */
private val JOURNALS = CHANGES + "-shm"

/** The room that a repair needs beside a new file of the size of the old one. */
private const val SPARE_BYTES = 1024L * 1024

/** How long the next try waits after a repair that failed. */
internal const val REPAIR_PAUSE_MS = 10_000L

/** How long a file that another error than damage closes is tried at a start before that counts. */
internal const val REPAIR_PATIENCE_MS = 60_000L

/** A damaged library waits for its repair, and nobody can use it. [cause] says why it waits. */
internal class LibraryWaits(cause: Exception) :
    SQLiteException("The library is damaged and waits for its repair", cause)

/**
 * A library file that is damaged. Android deletes such a file, and with it every playlist and the
 * history of the listener. Here a new file takes its place, with all that can be read of the old.
 *
 * The files alone say in which state the library is, so the app can end at any moment, and the next
 * start goes on from there:
 *
 * | Mark | Library file | State                                                                 |
 * |------|--------------|-----------------------------------------------------------------------|
 * | no   | any          | The library is in use.                                                |
 * | yes  | there        | It is damaged and waits. Each use of it first tries to copy its rows. |
 * | yes  | gone         | The copy is whole and has to take its place.                          |
 *
 * Nobody reads or changes a library that waits. So the copy holds what the library held when the
 * damage was found, no change has to be joined with it, and a sign-out that comes meanwhile is
 * finished on the repaired library as on any other one, see [AccountData.libraryIsBack].
 *
 * An error of the storage that is no damage can pass, so the library waits for its end. The mark
 * is as long as the number of starts of the app that met such an error. When a later start meets it
 * as well, and for a minute, the repair takes what can be read without it.
 */
internal class LibraryDamage(
    private val library: File,
    private val storage: RepairStorage = RepairStorage(),
    private val report: (String, Throwable?) -> Unit
) : DatabaseErrorHandler {
    private val mark = beside("waits")
    private val copy = beside("repaired")

    /** Is there until the listener has been told. */
    private val note = beside("untold")

    @Volatile private var marked: Boolean? = null

    /** Whether the library is damaged and not repaired yet. */
    val waits: Boolean get() = marked ?: mark.exists().also { marked = it }

    @Volatile private var unsaid = false

    /** Whether something of the library may be missing and the listener has not been told yet. */
    val untold: Boolean get() = unsaid || note.exists()

    /** Called when a read or a write finds damage, so that the library is read again. */
    var found: () -> Unit = {}

    private var failure: Exception? = null
    private var failedAt = 0L

    /** When this start of the app met an error that is no damage, which the mark counts once. */
    private var refusedAt: Long? = null

    // A change can run on the file, so it stays as it is until the next use of the library.
    override fun onCorruption(db: SQLiteDatabase) {
        report("damage found", null)
        if (marked == true) return
        marked = true
        written("mark of the damage") { mark.createNewFile() }
        found()
    }

    /**
     * Puts a new library, which [create] gives its tables, into the place of the damaged one. A
     * playlist whose name is lost gets [playlistName]. It throws [LibraryWaits] when that is not
     * possible now, such as with a full storage. The library is closed.
     */
    fun repair(playlistName: String, create: (SQLiteDatabase) -> Unit) {
        failure?.let { if (storage.now() - failedAt < REPAIR_PAUSE_MS) throw LibraryWaits(it) }
        try {
            if (library.exists()) {
                rejoin()
                copyRows(playlistName, create)
            }
            takePlace()
        } catch (error: SQLiteException) {
            throw waiting(error)
        } catch (error: IOException) {
            throw waiting(error)
        }
        failure = null
        refusedAt = null
    }

    /** Notes why the library waits, and gives that to its users. */
    private fun waiting(error: Exception): LibraryWaits {
        report("damaged library not repaired", error)
        if (failure == null) tell()
        failure = error
        failedAt = storage.now()
        if (error is UnreadNow && refusedAt == null) {
            written("start of the app") { mark.appendText("|") }
            refusedAt = failedAt
        }
        return LibraryWaits(error)
    }

    /** Whether the error that is no damage was there at an earlier start and stays at this one. */
    private fun stays(): Boolean {
        val since = refusedAt ?: return false
        return mark.length() > 1 && storage.now() - since >= REPAIR_PATIENCE_MS
    }

    private fun copyRows(playlistName: String, create: (SQLiteDatabase) -> Unit) {
        val size = library.length() + File(library.path + JOURNALS.first()).length()
        // An app that ended in a repair left an unfinished copy, whose room the next one needs.
        remove(copy)
        // A full phone cannot even open the file, which looks like a file that cannot be read.
        if (storage.room(library) < size + SPARE_BYTES) throw SQLiteFullException("No room")
        val last = stays()
        try {
            restoreLength()
        } catch (error: IOException) {
            //noinspection SilentCatch: thrown on, or written to the log by report
            if (!last) throw UnreadNow(error)
            report("head of the damaged library not read", error)
        }
        val salvaged = storage.create(copy).use { into ->
            into.setForeignKeyConstraintsEnabled(true)
            create(into)
            into.version = LIBRARY_VERSION
            LibrarySalvage(storage, into, playlistName, last).copy(library)
        }
        report(salvaged.toString(), null)
        if (salvaged.whole) told() else tell()
        // What the app could not read at all can be of use to a later version of it.
        if (salvaged.unread) keep() else delete(library)
    }

    /**
     * Puts the old file aside under a name of its own, with the changes that are not in it. They go
     * first, so that an app that ends in between still has a file without a name, which [rejoin]
     * finds.
     */
    private fun keep() {
        val number = (1..Int.MAX_VALUE).first { !beside("$KEPT$it").exists() }
        val kept = beside("$KEPT$number")
        for (suffix in CHANGES) {
            val changes = File(library.path + suffix)
            if (changes.length() > 0) move(changes, File(kept.path + suffix))
        }
        move(library, kept)
    }

    /** A repair that ended in [keep] left changes aside whose file is still in its place. */
    private fun rejoin() = keptFiles().forEach { file ->
        val suffix = CHANGES.firstOrNull { file.name.endsWith(it) } ?: return@forEach
        if (!File(file.path.removeSuffix(suffix)).exists()) {
            move(file, File(library.path + suffix))
        }
    }

    private fun keptFiles() = library.absoluteFile.parentFile?.listFiles().orEmpty()
        .filter { it.name.startsWith("${library.name}.$KEPT") }

    /** The old file is gone, and the copy is whole. */
    private fun takePlace() {
        // The changes that wait beside the old file are in the copy and must not get into it again.
        JOURNALS.map { File(library.path + it) }.forEach(::delete)
        if (copy.exists()) move(copy, library)
        delete(mark)
        marked = false
    }

    /** Notes that something may be missing, also for the next start. */
    private fun tell() {
        unsaid = true
        written("note of the damage") { note.createNewFile() }
    }

    fun told() {
        unsaid = false
        written("end of the note of the damage") { delete(note) }
    }

    /**
     * Removes the files that nobody could read, which can hold something of the account. The
     * changes of a file go before it, or [rejoin] would give them to a later library.
     */
    fun forgetKept() = keptFiles().sortedByDescending { it.name.length }.forEach(::delete)

    /**
     * A file that was cut short says that it has more pages than it holds, and SQLite refuses the
     * whole of it. Without that number it takes the pages that are there.
     */
    private fun restoreLength() = RandomAccessFile(library, "rw").use {
        val magic = ByteArray(MAGIC.length)
        if (it.length() < PAGE_COUNT_AT + Int.SIZE_BYTES) return@use
        it.readFully(magic)
        if (String(magic, Charsets.ISO_8859_1) != MAGIC) return@use
        it.seek(PAGE_SIZE_AT)
        // 1 stands for the largest page, which does not fit in the two bytes.
        val written = it.readUnsignedShort()
        val size = if (written == 1) MAX_PAGE else written
        it.seek(PAGE_COUNT_AT)
        val pages = it.readInt().toLong() and UNSIGNED
        if (pages * size > it.length()) {
            it.seek(PAGE_COUNT_AT)
            it.writeInt(0)
        }
    }

    /** Writes a mark. Without it the damage is found again, or the listener is told again. */
    private fun written(what: String, write: () -> Unit) = try {
        write()
    } catch (error: IOException) {
        //noinspection SilentCatch: written to the log by report
        report("$what not written", error)
    }

    private fun remove(database: File) {
        delete(database)
        JOURNALS.forEach { delete(File(database.path + it)) }
    }

    private fun delete(file: File) {
        if (file.exists() && !storage.delete(file)) throw IOException("File not removed")
    }

    private fun move(from: File, to: File) {
        if (!storage.move(from, to)) throw IOException("File not moved")
    }

    private fun beside(name: String) = File("${library.path}.$name")

    companion object {
        private const val KEPT = "damaged-"

        fun of(context: Context, name: String): LibraryDamage {
            val app = context.applicationContext
            return LibraryDamage(app.getDatabasePath(name)) { detail, error ->
                app.logFault(Fault.LIBRARY_DAMAGED, detail, error)
            }
        }
    }
}
