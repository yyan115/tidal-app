package io.github.yyan115.opentune

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils.cursorRowToContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.PartialDownload
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.job
import org.junit.rules.ExternalResource

/**
 * Leaves the data of the app as a test found it. The device tests share one app, and a later test,
 * or the same one in a second run, finds what a test leaves. A song that stays behind shows twice
 * in a list. A song that stays behind as downloaded, without the file that its test removed, is
 * never downloaded again, and a test that waits for its download waits for nothing.
 *
 * Every row of the library and every setting is put back, also the ones that were there before and
 * that the test changed. The player is emptied first, because it writes each song of its queue into
 * the library. A download is ended by the test that starts it, see [EmptyDownloadQueue]. The work
 * of the screens that have closed ends before the rows are put back. One that read ten thousand
 * saved tracks wrote them after that, and every later test loaded them with its screen.
 *
 * A test whose work has not ended after [threadsMs] fails here. So does one that leaves a job, a
 * part of a song or a file in the music folder, and the message names them. So does one after which
 * a queue is saved again, which the next screen would take over. The songs that a test copies into
 * the folder of the app for itself are not looked at. A step that fails does not keep the steps
 * after it from putting back what they put back, see [inTurn].
 */
@UnstableApi
class LibraryCleanup(
    private val threadsMs: Long = THREADS_MILLIS,
    private val leaveThePlayerEmpty: () -> Unit = ::emptyThePlayer
) : ExternalResource() {
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val library get() = app.library
    private val number = numbers.incrementAndGet()
    private var settings: Settings? = null
    private var tables = emptyList<String>()
    private var downloads = emptySet<String>()

    /** The copy when it is held outside the database, see [holdCopy]. */
    private var held: Map<String, List<ContentValues>>? = null

    /**
     * Takes the copy of the rows out of the database. A test that closes or replaces the file of
     * the library calls this first, because the database keeps the copy for its connection alone.
     * The library of such a test is small.
     */
    fun holdCopy() = library.atomically {
        val database = library.writableDatabase
        held = tables.associateWith { table ->
            database.rawQuery("SELECT * FROM temp.${copyOf(table)}", null).use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        add(ContentValues().also { cursorRowToContentValues(rows, it) })
                    }
                }
            }
        }
        tables.forEach { database.execSQL("DROP TABLE temp.${copyOf(it)}") }
    }

    override fun before() {
        settings = app.settings.state.value
        downloads = downloads()
        library.atomically {
            val database = library.writableDatabase
            tables = tablesOf(database)
            // The database keeps the copy itself, so that a long list costs no memory here.
            tables.forEach {
                database.execSQL("CREATE TEMP TABLE ${copyOf(it)} AS SELECT * FROM main.$it")
            }
        }
    }

    override fun after() {
        var ended = true
        inTurn(
            leaveThePlayerEmpty,
            // A player whose service has ended leaves its queue, and the next screen takes it over.
            { saved().edit().remove("queue").commit() },
            {
                waitFor { app.background.coroutineContext.job.children.none() }
                ended = AppThreads.awaitFree(threadsMs)
                putBackTheRows()
            },
            { settings?.let { found -> app.settings.update { found } } },
            // The rows are back in every case, but the work that goes on can still change them.
            {
                check(ended) {
                    "The app still works $threadsMs ms after the test, and what it writes now " +
                        "stays for the tests after this one. The log names the threads."
                }
            },
            ::failForADownloadThatStays,
            ::failForAQueueThatIsSavedAgain
        )
    }

    private fun putBackTheRows() {
        library.atomically {
            val database = library.writableDatabase
            // A row can name a row of a table that is put back later.
            database.execSQL("PRAGMA defer_foreign_keys = ON")
            tables.forEach { database.execSQL("DELETE FROM main.$it") }
            val apart = held
            tables.forEach { table ->
                if (apart == null) {
                    database.execSQL("INSERT INTO main.$table SELECT * FROM temp.${copyOf(table)}")
                    database.execSQL("DROP TABLE temp.${copyOf(table)}")
                } else {
                    apart.getValue(table).forEach {
                        val _ = database.insertOrThrow(table, null, it)
                    }
                }
            }
        }
    }

    private fun copyOf(table: String) = "kept_${number}_$table"

    private fun saved() = app.getSharedPreferences("playback", Context.MODE_PRIVATE)

    private fun failForAQueueThatIsSavedAgain() {
        val queue = saved().getString("queue", null) ?: return
        val titles = JsonCodec.decodeTracks(queue).map(Track::title)
        if (titles.isNotEmpty()) throw AssertionError("The test leaves a saved queue: $titles")
    }

    private fun failForADownloadThatStays() {
        var left = emptySet<String>()
        // Android takes a cancelled job and a deleted file off its lists a moment later.
        waitFor {
            left = downloads() - downloads
            left.isEmpty()
        }
        if (left.isNotEmpty()) throw AssertionError("The test leaves on the device: $left")
    }

    /** The unfinished jobs of the app, the parts of songs that it keeps and its files of songs. */
    private fun downloads(): Set<String> = buildSet {
        val unfinished = WorkInfo.State.entries.filterNot { it.isFinished }
        answered(WorkManager.getInstance(app).getWorkInfos(WorkQuery.fromStates(unfinished)))
            .forEach { add("the job ${it.id} with the tags ${it.tags}, ${it.state}") }
        PartialDownload.kept(app).forEach { add("the progress of the song $it") }
        File(app.filesDir, "downloads").listFiles().orEmpty().forEach { add("the part ${it.name}") }
        app.contentResolver.query(
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?",
            arrayOf(app.packageName),
            null
        )?.use { while (it.moveToNext()) add("the file ${it.getString(1)} (${it.getString(0)})") }
    }

    /**
     * The answer of WorkManager, which does its tasks one after the other. While the answer is
     * late, the stacks of its threads and of the main thread say what holds it, in the log and in
     * the failure.
     */
    private fun <T> answered(asked: Future<T>): T {
        val begun = SystemClock.uptimeMillis()
        while (true) {
            try {
                return asked.get(LOOK_SECONDS, TimeUnit.SECONDS)
            } catch (late: TimeoutException) {
                val waited = (SystemClock.uptimeMillis() - begun) / 1_000
                val held = "WorkManager gave no answer in $waited s\n" + stacksThatCanHoldIt()
                Log.w("LibraryCleanup", held)
                if (waited >= ANSWER_SECONDS) throw AssertionError(held, late)
            }
        }
    }

    private fun stacksThatCanHoldIt() = Thread.getAllStackTraces().entries.filter { (thread, _) ->
        thread == Looper.getMainLooper().thread || "WM" in thread.name ||
            "androidx.work" in thread.name
    }.joinToString("\n") { (thread, stack) ->
        "${thread.name} ${thread.state}\n" + stack.take(24).joinToString("\n") { "    at $it" }
    }

    private fun tablesOf(database: SQLiteDatabase): List<String> = database.rawQuery(
        "SELECT name FROM main.sqlite_master WHERE type='table' " +
            "AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'",
        null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    private companion object {
        const val SETTLE_MILLIS = 5_000L

        /** A service that ends writes the queue of its player before it is gone. */
        const val SERVICE_MILLIS = 20_000L

        /** In four runs of all device tests, no work went on for more than 5 seconds. */
        const val THREADS_MILLIS = 20_000L

        /** A rule has no time limit of its own, and one that waits for ever stops the whole run. */
        const val ANSWER_SECONDS = 20L

        /** How often a late answer of WorkManager is looked into. */
        const val LOOK_SECONDS = 2L

        /** Each rule has copies of its own, so that a test of the rule can run another one. */
        val numbers = AtomicInteger()

        /**
         * Waits until [done], or until [millis] have passed and the state was looked at as often
         * as every 33 ms of them. A stop of the phone is one long look, so it does not use up the
         * limit.
         */
        fun waitFor(millis: Long = SETTLE_MILLIS, done: () -> Boolean) {
            val end = System.currentTimeMillis() + millis
            var looks = 0L
            while (!done() && (System.currentTimeMillis() < end || looks < millis / 33)) {
                Thread.sleep(20)
                looks++
            }
        }

        // Android gives an app only its own services.
        @Suppress("DEPRECATION")
        fun emptyThePlayer() {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
            val runs = app.getSystemService(ActivityManager::class.java)
                .getRunningServices(Int.MAX_VALUE)
                .any { it.service.className == PlaybackService::class.java.name }
            // A service that Android no longer lists can still write the queue while it ends.
            if (runs) {
                EmptyPlayer().empty()
            } else {
                waitFor(SERVICE_MILLIS) { PlaybackService.openSession == null }
            }
        }
    }
}

/**
 * Runs each step also when one before it failed, and then fails with the first failure, which holds
 * the later ones. So a failure of one step leaves no data of a test for the tests after it.
 */
internal fun inTurn(vararg steps: () -> Unit) {
    val failures = steps.mapNotNull { runCatching(it).exceptionOrNull() }
    val first = failures.firstOrNull() ?: return
    failures.drop(1).forEach(first::addSuppressed)
    throw first
}
