package io.github.yyan115.opentune

import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue

/**
 * A second process with the code and the user of the app, which repairs a library and stands still
 * at a step. A test cannot end the process that it runs in, so it ends this one.
 */
@UnstableApi
object RepairProcess {
    private const val STANDS = "stands in process "
    private const val LIMIT_SECONDS = 20L

    /** Ends a repair of [library] before the step with the number [step], as Android does it. */
    fun endAt(step: Int, library: File) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val code = listOf(instrumentation.targetContext, instrumentation.context)
            .joinToString(":") { it.applicationInfo.sourceDir }
        val process = ProcessBuilder(
            "/system/bin/app_process",
            "-Djava.class.path=$code",
            "/system/bin",
            RepairProcess::class.java.name,
            library.path,
            "$step"
        ).redirectErrorStream(true).start()
        val said = mutableListOf<String>()
        process.inputStream.bufferedReader().use { lines ->
            // The process ends its output when it cannot start.
            while (said.lastOrNull()?.startsWith(STANDS) != true) said += lines.readLine() ?: break
            val stands = said.lastOrNull().orEmpty()
            assertTrue("Step $step: $said", stands.startsWith(STANDS))
            Process.killProcess(stands.removePrefix(STANDS).toInt())
        }
        assertTrue("Not ended", process.waitFor(LIMIT_SECONDS, TimeUnit.SECONDS))
    }

    /** What the second process does. [arguments] are the file of the library and the step. */
    @JvmStatic
    fun main(arguments: Array<String>) {
        val file = File(arguments[0])
        val storage = FailingStorage()
        storage.endsAt = arguments[1].toInt()
        storage.ends = {
            println(STANDS + Process.myPid())
            // Nothing is ever written to it. The process stands here until the test ends it.
            val _ = System.`in`.read()
        }
        val damage = LibraryDamage(file, storage) { what, _ -> println(what) }
        val store = LibraryStore(NoApp(file), file.name, damage)
        damage.repair("Playlist", store::onCreate)
    }

    /** The process has no app around it. The library asks only for its folders. */
    private class NoApp(private val file: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File? = file.parentFile
        override fun getDatabasePath(name: String): File = file
    }
}
