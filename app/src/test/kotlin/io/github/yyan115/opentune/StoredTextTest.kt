package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.WidgetState
import io.github.yyan115.opentune.playback.putQueue
import io.github.yyan115.opentune.playback.songRecord
import io.github.yyan115.opentune.playback.trackMetadata
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * A title that ends in half an emoji, as a service can send it, is stored as the sign for an
 * unreadable one, and is read back as that sign. The text is read from the file that was written,
 * by a preferences object that has not seen the writes, as the next start of the app reads it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StoredTextTest {
    private val application get() = ApplicationProvider.getApplicationContext<Application>()
    private val half = Character.toChars(0x1F600).first()
    private val title = "ends in half $half"
    private val unreadable = Char(0xFFFD)
    private val expected = "ends in half $unreadable"

    private fun fresh(name: String): SharedPreferences {
        ReflectionHelpers.callStaticMethod<Any?>(
            Class.forName("android.app.QueuedWork"),
            "waitToFinish"
        )
        val file = File(application.dataDir, "shared_prefs/$name.xml")
        return ReflectionHelpers.callConstructor(
            Class.forName("android.app.SharedPreferencesImpl"),
            ClassParameter.from(File::class.java, file),
            ClassParameter.from(Int::class.javaPrimitiveType!!, Context.MODE_PRIVATE)
        ) as SharedPreferences
    }

    private fun restored(records: List<String>): SavedQueue.Restored? {
        val snapshot = QueueSnapshot(records, List(records.size) { false }, 0, 7, false, 0)
        application.getSharedPreferences("playback-test", Context.MODE_PRIVATE).edit().clear()
            .putQueue(snapshot).commit()
        return SavedQueue.read(fresh("playback-test").all) {
            runCatching { JsonCodec.decodeTracks(it) }.getOrNull()
        }
    }

    @Test fun aTitleWithHalfAnEmojiComesBackFromTheSavedQueueOfTheItems() {
        val record = trackMetadata(Track("1", title, title, "Album")).build().songRecord!!
        val tracks = restored(listOf(record))!!.tracks
        assertEquals(expected, tracks.single().title)
        assertEquals(expected, tracks.single().artist)
    }

    @Test fun aRecordThatIsNotWellFormedComesBackFromTheSavedQueue() {
        val record = JsonCodec.encodeTrack(Track("1", title, title, "Album")).toString()
        assertEquals(expected, restored(listOf(record))!!.tracks.single().title)
    }

    @Test fun aSignThatIsWholeComesBackFromTheSavedQueue() {
        val whole = "Walk " + String(Character.toChars(0x1F600))
        val record = JsonCodec.storeTrack(Track("1", whole, "A"))
        assertEquals(whole, restored(listOf(record))!!.tracks.single().title)
    }

    @Test fun aTitleWithHalfAnEmojiComesBackFromTheWidget() {
        WidgetState.write(application, WidgetState.Snapshot(title, title, true))
        val values = fresh("widget")
        assertEquals(expected, values.getString("title", null))
        assertEquals(expected, values.getString("artist", null))
    }
}
