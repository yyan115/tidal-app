package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.LogCleaner
import io.github.yyan115.opentune.core.Track
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * What the app did and why, as one timeline in a file of the app. Nothing sends it anywhere: it
 * leaves the phone only when the listener saves or shares it. Every line is cleaned of what could
 * name the listener before it is written. A song is kept apart from the words of its line, so that
 * the listener decides whether its name is part of what they share. The newest [limit] bytes are
 * kept.
 */
class DebugLog(
    private val file: File,
    private val limit: Int = 2 * 1024 * 1024,
    private val now: () -> Long = System::currentTimeMillis
) {
    enum class Category { APP, PLAYER, QUEUE, CTRL, AUDIO, NET, TIDAL, DL, SET, ERROR }

    /**
     * A song of a line. [name] is empty for a file of the listener, whose name can be the name of
     * the file.
     */
    data class Song(val id: String, val name: String)

    /** One line. [text] holds [SONG] where the song stands. */
    data class Entry(val category: Category, val at: Long, val text: String, val song: Song? = null)

    // One thread writes, so that a screen or the player never waits for the storage.
    private val writer = Executors.newSingleThreadExecutor {
        Thread(it, "debug-log").apply { isDaemon = true }
    }
    private var size = -1L
    private var lost = 0
    private var lostCause = ""

    fun add(category: Category, text: String, song: Song? = null) {
        val entry = entry(category, text, song)
        writer.execute { keep(entry) }
    }

    /**
     * Stored data that the app reads back with [read], such as a cache or a saved queue. Data that
     * cannot be read gives null, and [fault] is written with [what], so that a cache that the app
     * ignores still shows in the log.
     */
    inline fun <T> readOrNull(fault: Fault, what: String, read: () -> T): T? = try {
        read()
    } catch (error: Exception) {
        if (error is kotlin.coroutines.cancellation.CancellationException) throw error
        fault(fault, what, error)
        null
    }

    /**
     * Writes [entry]. A line that the storage refuses cannot go into this same log, so the lines
     * that were lost are counted and the count goes in with the next line that can be written.
     */
    private fun keep(entry: Entry) {
        try {
            if (lost > 0) {
                write(entry(Category.APP, "$lost log lines lost: $lostCause", null))
                lost = 0
            }
            write(entry)
        } catch (error: java.io.IOException) {
            //noinspection SilentCatch: the log counts its lost lines and writes the count with its next line
            lost++
            lostCause = describe(error)
        }
    }

    /** Writes [fault] with what is known about the case: [detail] and the chain of [cause]. */
    fun fault(fault: Fault, detail: String? = null, cause: Throwable? = null, song: Song? = null) =
        //noinspection ErrorWithoutFault: this is the one place that writes the faults
        add(Category.ERROR, faultText(fault, detail, cause), song)

    /** Written before this returns, because the app ends after it. */
    fun crash(error: Throwable) {
        try {
            writer.submit(
                Callable { keep(entry(Category.ERROR, faultText(Fault.CRASH, null, error), null)) }
            ).get()
        } catch (interrupted: InterruptedException) {
            //noinspection SilentCatch: the app ends right after this, and the interrupt is passed on
            Thread.currentThread().interrupt()
        } catch (failed: java.util.concurrent.ExecutionException) {
            //noinspection SilentCatch: the crash line itself failed to be written, and the app ends right after this
            android.util.Log.e("OpenTune", "crash not logged", failed)
        }
    }

    /**
     * Takes the songs out of every line, and keeps what happened and when. It runs before another
     * listener is signed in, who has nothing to do with the songs of the one before.
     */
    fun forgetSongs() = writer.execute {
        try {
            if (file.exists()) {
                replace(
                    lines().map {
                        it.split('\t').take(SONG_PLACE).joinToString("\t")
                    }
                )
            }
        } catch (error: java.io.IOException) {
            //noinspection SilentCatch: the log counts its lost lines and writes the count with its next line
            lost++
            lostCause = describe(error)
        }
    }

    fun entries(): List<Entry> = writer.submit(Callable { lines().mapNotNull(::parse) }).get()

    private fun entry(category: Category, text: String, song: Song?): Entry = Entry(
        category,
        now(),
        flat(LogCleaner.clean(flat(text))),
        song?.let { Song(flat(it.id), flat(it.name)) }
    )

    private fun flat(text: String) = text.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')

    private fun lines(): List<String> = if (file.exists()) file.readLines() else emptyList()

    private fun write(entry: Entry) {
        file.parentFile?.mkdirs()
        if (size < 0) size = if (file.exists()) file.length() else 0
        val line = listOfNotNull(
            entry.category.name,
            entry.at.toString(),
            entry.text,
            entry.song?.id,
            entry.song?.name
        ).joinToString("\t") + "\n"
        file.appendText(line)
        size += line.toByteArray().size
        // The file is cut back in steps, not at every line.
        if (size > limit + limit / 10) cut()
    }

    private fun cut() {
        var room = limit
        val kept = lines().takeLastWhile {
            room -= it.toByteArray().size + 1
            room >= 0
        }
        replace(kept)
    }

    private fun replace(lines: List<String>) {
        val next = File(file.path + ".new")
        next.writeText(lines.joinToString("") { it + "\n" })
        next.renameTo(file)
        size = file.length()
    }

    private fun parse(line: String): Entry? {
        val parts = line.split('\t')
        val category = Category.entries.firstOrNull { it.name == parts[0] } ?: return null
        if (parts.size < 3) return null
        val song = if (parts.size >= 5) Song(parts[3], parts[4]) else null
        return Entry(category, parts[1].toLongOrNull() ?: return null, parts[2], song)
    }

    companion object {
        const val SONG = "{song}"

        /** The parts of a stored line before its song: the category, the time and the words. */
        private const val SONG_PLACE = 3

        fun faultText(fault: Fault, detail: String?, cause: Throwable?): String = listOfNotNull(
            fault.text,
            detail?.takeIf { it.isNotBlank() },
            cause?.let { describe(it, messages = !fault.storedData) }
        ).joinToString(": ")

        fun song(track: Track) =
            Song(track.id, if (track.isFile) "" else "\"${track.title}\" by ${track.artist}")

        /**
         * Whether [error] is a failure to read text. The message of such a failure quotes the text
         * that it could not read, in a form that depends on the reader and on the version of
         * Android, so the log never holds it.
         */
        private fun readsText(error: Throwable) = error is org.json.JSONException ||
            error is org.xml.sax.SAXException ||
            error is org.xmlpull.v1.XmlPullParserException ||
            error is java.text.ParseException ||
            error is java.time.format.DateTimeParseException ||
            error is NumberFormatException ||
            error is java.net.URISyntaxException ||
            error is java.net.MalformedURLException

        /**
         * The kinds of the error and of its causes, their messages, and where it arose. The message
         * of a failure to read text is left out, and so is every message when [messages] is false,
         * as for stored data that the app cannot read.
         */
        fun describe(error: Throwable, messages: Boolean = true): String {
            val chain = generateSequence(error) { it.cause }.take(4).toList()
            // The status of an answer of a service is the fact that the message of the exception,
            // which is written for the listener, leaves out.
            val causes = chain.joinToString(" > ") { cause ->
                cause.javaClass.name + (
                    (cause as? io.github.yyan115.opentune.core.ServiceException)?.let {
                        " HTTP ${it.status}"
                    }
                        ?: ""
                    ) + (
                    cause.message?.takeIf { messages && !readsText(cause) }?.let { " ($it)" }
                        ?: ""
                    )
            }
            val frames = chain.last().stackTrace.take(6).joinToString(" ") {
                "at ${it.className}.${it.methodName}:${it.lineNumber}"
            }
            return "$causes $frames".replace('\n', ' ').trim()
        }

        /**
         * The entries as the lines that are shown and shared: the time to the millisecond, the
         * category and the words of each, and the date where it changes. A line about a song starts
         * with the song. Songs are numbered in the order in which they appear, and named only when
         * [names] is on. A line written by an older version holds the song where its words name it.
         */
        fun format(entries: List<Entry>, names: Boolean): List<String> {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
            val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
            val numbers = HashMap<String, Int>()
            var shown = ""
            val lines = ArrayList<String>(entries.size + 4)
            for (entry in entries) {
                val moment = Date(entry.at)
                val date = day.format(moment)
                if (date != shown) {
                    shown = date
                    lines += date
                }
                val song = entry.song?.let { song ->
                    val number = "song #${numbers.getOrPut(song.id) { numbers.size + 1 }}"
                    when {
                        song.name.isEmpty() -> "$number (local file)"
                        names -> "$number ${song.name}"
                        else -> number
                    }
                }
                val words = when {
                    song == null -> entry.text
                    SONG in entry.text -> entry.text.replace(SONG, song)
                    else -> "$song: ${entry.text}"
                }
                lines += "${time.format(moment)} ${entry.category.name.padEnd(6)} $words"
            }
            return lines
        }
    }
}
