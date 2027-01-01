package io.github.yyan115.opentune

import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/**
 * The music goes on while the library cannot be read, also a shuffle that asks the library which
 * songs played lately.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ShuffleWithoutALibraryTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val path get() = stage.app.getDatabasePath("library.db")

    @After fun removeTheLibrary() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
        DamagedLibraries.remove(path)
    }

    /** Leaves the app with a library that waits for a repair, for which there is no room. */
    private fun theLibraryWaits() {
        stage.app.library.close()
        DamagedLibraries.waits(path)
        val storage = FailingStorage().apply { room = 0 }
        val library = LibraryStore(stage.app, path.name, LibraryDamage(path, storage) { _, _ -> })
        ReflectionHelpers.setField(stage.app, "library\$delegate", lazyOf(library))
    }

    @Test fun aShuffledListPlaysWhileTheLibraryCannotBeRead() {
        val songs = stage.songs(3)
        songs.forEach(stage.app.library::save)
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 60) }
        stage.player.shuffleModeEnabled = true
        stage.until("shuffle is on") { stage.model.state.value.playback.shuffle }
        theLibraryWaits()
        val _ = assertThrows(SQLiteException::class.java) {
            val _ = stage.app.library.playedSince(0)
        }
        stage.model.play(songs)
        stage.until("the shuffled list plays") {
            stage.player.mediaItemCount == songs.size && stage.player.isPlaying
        }
        assertEquals(songs.map { it.id }.toSet(), stage.queue.toSet())
    }
}
