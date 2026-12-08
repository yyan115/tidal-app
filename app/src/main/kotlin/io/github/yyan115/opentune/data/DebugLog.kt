package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.LogCleaner
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * What happened to playback and which errors came, kept in a file of the app. Nothing sends it anywhere: it leaves the phone only when the listener
 * saves or shares it. Every line is cleaned of what could name the listener before it is written, and only the newest [limit] lines are kept.
 */
class DebugLog(private val file: File, private val limit: Int = 1_000, private val now: () -> Long = System::currentTimeMillis) {
    enum class Kind(val mark: Char) { PLAYBACK('P'), ERROR('E') }
    data class Entry(val kind: Kind, val at: Long, val text: String)

    // One thread writes, so that a screen never waits for the storage.
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "debug-log").apply { isDaemon = true } }
    private var count = -1

    fun playback(text: String) = add(Kind.PLAYBACK, text)

    fun error(text: String, cause: Throwable? = null) = add(Kind.ERROR, if (cause == null) text else "$text: ${describe(cause)}")

    /** Written before this returns, because the app ends after it. */
    fun crash(error: Throwable) {
        runCatching { writer.submit(Callable { write(Entry(Kind.ERROR, now(), LogCleaner.clean("Crash: ${describe(error)}"))) }).get() }
    }

    private fun add(kind: Kind, text: String) {
        val entry = Entry(kind, now(), LogCleaner.clean(text.replace('\n', ' ')))
        writer.execute { runCatching { write(entry) } }
    }

    fun entries(): List<Entry> = writer.submit(Callable { lines().mapNotNull(::parse).takeLast(limit) }).get()

    private fun lines(): List<String> = if (file.exists()) file.readLines() else emptyList()

    private fun write(entry: Entry) {
        file.parentFile?.mkdirs()
        if (count < 0) count = lines().size
        file.appendText("${entry.kind.mark}\t${entry.at}\t${entry.text}\n")
        // The file is cut back in steps, not at every line.
        if (++count > limit + limit / 5) {
            val kept = lines().takeLast(limit)
            file.writeText(kept.joinToString("\n", postfix = "\n"))
            count = kept.size
        }
    }

    private fun parse(line: String): Entry? {
        val parts = line.split('\t', limit = 3)
        if (parts.size != 3) return null
        val kind = Kind.entries.firstOrNull { it.mark.toString() == parts[0] } ?: return null
        return Entry(kind, parts[1].toLongOrNull() ?: return null, parts[2])
    }

    companion object {
        /** The kinds of the error and of its causes, their messages, and where it arose. */
        fun describe(error: Throwable): String {
            val chain = generateSequence(error) { it.cause }.take(4).toList()
            val causes = chain.joinToString(" > ") { cause -> cause.javaClass.name + (cause.message?.let { " ($it)" } ?: "") }
            val frames = chain.last().stackTrace.take(6).joinToString(" ") { "at ${it.className}.${it.methodName}:${it.lineNumber}" }
            return "$causes $frames".replace('\n', ' ').trim()
        }

        /** The entries as lines of the report: the time of each, and the date when it changes. */
        fun format(entries: List<Entry>): List<String> {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
            val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
            var shown = ""
            return entries.flatMap { entry ->
                val date = day.format(Date(entry.at))
                listOfNotNull(date.takeIf { it != shown }?.also { shown = it }, "${time.format(Date(entry.at))}  ${entry.text}")
            }
        }
    }
}
