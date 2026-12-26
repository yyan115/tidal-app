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
class LongPlayMeasure(private val app: OpenTuneApp) {
    private val readings = JSONArray()

    /**
     * What the process holds [atMs] after the start of the run: the Java heap after a collection,
     * the native heap, all memory of its own and its threads, and the processor time that it used
     * since it started. The memory of its own is what no other process shares and what Android
     * cannot read again from a file. The pages of the app file come and go with the free memory of
     * the phone and are no part of it.
     */
    fun read(atMs: Long) {
        Runtime.getRuntime().gc()
        val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val swapped = memory.getMemoryStat("summary.total-swap").toIntOrNull() ?: 0
        val java = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1024
        readings.put(
            JSONObject().put("ms", atMs).put("java_kb", java)
                .put("native_kb", Debug.getNativeHeapAllocatedSize() / 1024)
                .put("process_kb", memory.totalPrivateDirty + swapped)
                .put("threads", File("/proc/self/task").list().orEmpty().size)
                .put("processor_ms", Process.getElapsedCpuTime())
        )
    }

    /**
     * The size of the files of the app by the folder that holds them. The libraries belong to the
     * installed app, and the code cache to Android.
     */
    private fun files() = JSONObject().apply {
        app.dataDir.listFiles().orEmpty().filter { it.name !in listOf("lib", "code_cache") }
            .forEach { folder ->
                val held = folder.walkTopDown().filter(File::isFile).sumOf(File::length)
                put(folder.name, held)
            }
    }

    /** The report of a run in which [played] songs played to their end and that broke [broken]. */
    fun report(
        played: Int,
        longestSilenceMs: Long,
        broken: List<String>,
        served: Map<String, Long>
    ): String = JSONObject().put("android", Build.VERSION.SDK_INT).put("played", played)
        .put("broken", JSONArray(broken))
        .put("longest_silence_ms", longestSilenceMs)
        .put("served", JSONObject(served.filterKeys(String::isNotEmpty)))
        .put("served_otherwise", served[""] ?: 0).put("files", files())
        .put("readings", readings).toString()
}
