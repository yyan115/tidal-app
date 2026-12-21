package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.MadeUp
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.AppSettings
import io.github.yyan115.opentune.data.RepeatWindow
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.playback.putQueue
import io.github.yyan115.opentune.ui.SYSTEM_THEME
import io.github.yyan115.opentune.ui.appThemes
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The preferences of Android as the next start of the app reads them: the file that was written,
 * read by a preferences object that has not seen the writes. Writing to the object that wrote is
 * no proof, because it holds the values in memory.
 */
internal object StoredPreferences {
    private val application get() = ApplicationProvider.getApplicationContext<Application>()

    /** Waits until the writes that were started with apply() are in the file. */
    fun flush() {
        val queuedWork = Class.forName("android.app.QueuedWork")
        ReflectionHelpers.callStaticMethod<Any?>(queuedWork, "waitToFinish")
    }

    /** A preferences object that reads the file of [name] from the start. */
    fun fresh(name: String): SharedPreferences {
        val file = File(application.dataDir, "shared_prefs/$name.xml")
        return ReflectionHelpers.callConstructor(
            Class.forName("android.app.SharedPreferencesImpl"),
            ClassParameter.from(File::class.java, file),
            ClassParameter.from(Int::class.javaPrimitiveType!!, Context.MODE_PRIVATE)
        ) as SharedPreferences
    }

    /** The context that hands out the preferences of the file that [fresh] reads. */
    fun reading(name: String): Context {
        val preferences = fresh(name)
        return object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = application
            override fun getSharedPreferences(name: String?, mode: Int) = preferences
        }
    }
}

/**
 * The settings, the saved play queue: what goes in comes out, as the next start of the app reads
 * it from the file. The content is made up from the seed of the run.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StoredPreferencesTest {
    private val application get() = ApplicationProvider.getApplicationContext<Application>()

    // The settings

    private val servers = listOf(
        "https://api.listenbrainz.org",
        "https://listenbrainz.example.org/",
        "http://192.168.1.5:8080/path",
        "https://example.org/%E3%83%AA",
        "https://exämple.org/"
    )
    private val folders = listOf(
        "",
        "content://com.android.externalstorage.documents/tree/primary%3AMusic",
        "content://provider/tree/%E6%97%A5%E6%9C%AC%E8%AA%9E",
        "content://a/tree/" + "x".repeat(2_000)
    )
    private val themes = listOf(SYSTEM_THEME) + appThemes.map { it.id }

    private fun settings(random: Random): Settings {
        val downloads = listOf(false to false, true to false, false to true).random(random)
        val levels = { List(random.nextInt(0, 12)) { random.nextInt(-3_000, 3_000) } }
        return Settings(
            quality = AudioQuality.entries.random(random),
            mobileQuality = AudioQuality.entries.random(random),
            downloadOnWifi = random.nextBoolean(),
            offline = random.nextBoolean(),
            theme = themes.random(random),
            normalization = listOf("off", "track", "album").random(random),
            equalizer = random.nextBoolean(),
            equalizerLevels = levels() +
                listOf(Int.MIN_VALUE, Int.MAX_VALUE).take(random.nextInt(3)),
            equalizerCustom = levels(),
            equalizerUsesCustom = random.nextBoolean(),
            bitPerfect = random.nextBoolean(),
            allowAiContent = random.nextBoolean(),
            downloadSaved = downloads.first,
            downloadPlayed = downloads.second,
            scrobble = random.nextBoolean(),
            scrobbleServer = servers.random(random),
            welcomeDone = random.nextBoolean(),
            autoplay = random.nextBoolean(),
            avoidRepeatMinutes = listOf(0, 1, RepeatWindow.MAX_MINUTES, random.nextInt(0, 99_999))
                .random(random),
            visualizer = random.nextBoolean(),
            checkUpdates = random.nextBoolean(),
            setupPending = random.nextBoolean(),
            setupShown = random.nextBoolean(),
            downloadFolder = folders.random(random)
        )
    }

    /** Writes [written] and reads it as the next start does. */
    private fun again(written: Settings): Settings {
        AppSettings(application).update { written }
        StoredPreferences.flush()
        return AppSettings(StoredPreferences.reading("settings")).state.value
    }

    @Test fun theDefaultSettingsComeBack() {
        assertEquals(Settings(), again(Settings()))
    }

    @Test fun madeUpSettingsComeBackFromTheFile() {
        val random = Random(MadeUp.seed)
        repeat(MadeUp.cases(60)) { number ->
            val written = settings(random)
            assertEquals("case $number", written, again(written))
        }
    }

    @Test fun theLargestAndSmallestNumbersComeBack() {
        val written = Settings(
            equalizerLevels = listOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE),
            equalizerCustom = listOf(Int.MAX_VALUE),
            avoidRepeatMinutes = Int.MAX_VALUE
        )
        assertEquals(written, again(written))
        assertEquals(
            Settings(equalizerLevels = emptyList(), avoidRepeatMinutes = Int.MIN_VALUE),
            again(Settings(equalizerLevels = emptyList(), avoidRepeatMinutes = Int.MIN_VALUE))
        )
    }

    @Test fun theTwoDownloadSettingsThatExcludeEachOtherComeBackAsOne() {
        val states = listOf(false to false, true to false, false to true, true to true)
        for ((saved, played) in states) {
            val back = again(Settings(downloadSaved = saved, downloadPlayed = played))
            assertEquals("saved $saved, played $played", saved, back.downloadSaved)
            assertEquals("saved $saved, played $played", played && !saved, back.downloadPlayed)
        }
    }

    // The saved queue

    private fun snapshot(queue: List<Track>, index: Int, position: Long) = QueueSnapshot(
        queue.map { JsonCodec.encodeTrack(it).toString() },
        List(queue.size) { it % 3 == 0 },
        index,
        position,
        shuffle = true,
        repeat = 2
    )

    /** Saves [queue] as the service does and reads it as the next start does. */
    private fun savedQueue(queue: List<Track>, index: Int, position: Long): SavedQueue.Restored? {
        val saved = application.getSharedPreferences("playback-test", Context.MODE_PRIVATE)
        saved.edit().clear().putQueue(snapshot(queue, index, position)).commit()
        return SavedQueue.read(StoredPreferences.fresh("playback-test").all) {
            runCatching { JsonCodec.decodeTracks(it) }.getOrNull()
        }
    }

    private fun restored(queue: List<Track>, index: Int, position: Long) =
        SavedQueue.Restored(queue, List(queue.size) { it % 3 == 0 }, index, position, true, 2)

    @Test fun aSavedQueueOfEverySizeComesBackFromTheFile() {
        val random = Random(MadeUp.seed)
        for (size in listOf(1, 2, 3, 100, 10_000)) {
            val queue = MadeUp.tracks(random, size)
            for ((index, position) in listOf(0 to 0L, size - 1 to Long.MAX_VALUE)) {
                assertEquals(
                    "$size tracks, place $index",
                    restored(queue, index, position),
                    savedQueue(queue, index, position)
                )
            }
        }
    }

    @Test fun aSavedQueueWithNoTrackIsNoQueue() {
        assertNull(savedQueue(emptyList(), 0, 0))
    }

    @Test fun everySignComesBackInASavedQueue() {
        for ((name, sign) in MadeUp.signs) {
            val queue = listOf(Track("1", sign, sign, sign, tags = listOf(sign)))
            assertEquals(name, restored(queue, 0, 7), savedQueue(queue, 0, 7))
        }
    }
}
