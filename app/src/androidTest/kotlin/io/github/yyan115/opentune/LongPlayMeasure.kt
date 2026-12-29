package io.github.yyan115.opentune

import android.os.Build
import android.os.Debug
import android.os.Process
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a long play run costs the phone: the memory and the processor time of the process over the
 * run, the bytes that the fake TIDAL served and the size of the files of the app at its end.
 * scripts/long_play_result.py reads the report and holds the numbers to their budgets.
 */
class LongPlayMeasure(private val app: OpenTuneApp, readings: Int) {
    // Made before the first reading, so that keeping a reading adds nothing to the heap that the
    // readings measure.
    private val table = Array(readings) { LongArray(NUMBERS.size + PARTS.size) }
    private var count = 0

    /**
     * What the process holds [atMs] after the start of the run: the Java heap after a collection,
     * what is allocated in the native heap, all memory of its own and its threads, and the
     * processor time that it used since it started. The pages of the app file come and go with the
     * free memory of the phone and are no part of it.
     *
     * The memory of its own is its private dirty pages and its share of the pages that are swapped
     * out. Two numbers of Android are not what the app holds, and they can grow by megabytes in a
     * run in which the app holds nothing more:
     * - The pages of the allocator of the native heap. The allocator keeps freed pages for a while,
     *   so the native heap counts by what is allocated in it.
     * - The swapped out pages of Android, which count each page whole, also a page that the app
     *   shares with every other app. They count by the share of the app in each one (SwapPss).
     */
    fun read(atMs: Long) {
        Runtime.getRuntime().gc()
        val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val java = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1024
        val native = Debug.getNativeHeapAllocatedSize() / 1024
        val swapped = swapShare()
        val row = table[count++]
        row[0] = atMs
        row[1] = java
        row[2] = native
        row[3] = memory.totalPrivateDirty - memory.nativePrivateDirty + native + swapped
        row[4] = File("/proc/self/task").list().orEmpty().size.toLong()
        row[5] = Process.getElapsedCpuTime()
        row[6] = swapped
        PARTS.forEachIndexed { index, part ->
            row[NUMBERS.size + index] = memory.getMemoryStat("summary.$part").toLong()
        }
    }

    /** The share of the process in what is swapped out, in kilobytes. */
    private fun swapShare(): Long = File("/proc/self/smaps_rollup").useLines { lines ->
        lines.first { it.startsWith("SwapPss:") }.filter(Char::isDigit).toLong()
    }

    /**
     * The readings as the report has them. The parts of the memory of the process are those of
     * Android (Debug.MemoryInfo): they count the memory of its own that Android can read again
     * from a file too, so they do not add up to the number of the whole process.
     */
    private fun readings() = JSONArray(
        table.take(count).map { row ->
            val parts = JSONObject()
            PARTS.forEachIndexed { index, part -> parts.put(part, row[NUMBERS.size + index]) }
            val reading = JSONObject().put("parts_kb", parts)
            NUMBERS.forEachIndexed { index, name -> reading.put(name, row[index]) }
            reading
        }
    )

    /**
     * The size of the files of the app by the folder that holds them. The libraries belong to the
     * installed app, and the code cache to Android. They are counted while the player still holds
     * its queue, as the app keeps it: the empty queue that the end of the run leaves is written
     * before or after a later count, by chance.
     */
    fun files() = JSONObject().apply {
        checkpointLibrary()
        app.dataDir.listFiles().orEmpty().filter { it.name !in listOf("lib", "code_cache") }
            .forEach { folder ->
                val held = folder.walkTopDown().filter(File::isFile).sumOf(File::length)
                put(folder.name, held)
            }
    }

    /**
     * Writes the log of the library into its database and empties the log. SQLite does that only
     * after a thousand pages, so without this the size of the files depends on the moment at which
     * it did that last.
     */
    private fun checkpointLibrary() {
        app.library.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { row ->
            check(row.moveToFirst() && row.getInt(0) == 0) {
                "The log of the library was not written into its database"
            }
        }
    }

    /** The report of a run in which [played] songs played to their end and that broke [broken]. */
    fun report(
        played: Int,
        longestSilenceMs: Long,
        broken: List<String>,
        served: Map<String, Long>,
        files: JSONObject
    ): String = JSONObject().put("android", Build.VERSION.SDK_INT).put("played", played)
        .put("broken", JSONArray(broken))
        .put("longest_silence_ms", longestSilenceMs)
        .put("served", JSONObject(served.filterKeys(String::isNotEmpty)))
        .put("served_otherwise", served[""] ?: 0).put("files", files)
        .put("readings", readings()).toString()

    private companion object {
        val NUMBERS = listOf(
            "ms",
            "java_kb",
            "native_kb",
            "process_kb",
            "threads",
            "processor_ms",
            "swap_share_kb"
        )
        val PARTS = listOf(
            "java-heap", "native-heap", "code", "stack", "graphics", "private-other", "system",
            "total-pss", "total-swap"
        )
    }
}
