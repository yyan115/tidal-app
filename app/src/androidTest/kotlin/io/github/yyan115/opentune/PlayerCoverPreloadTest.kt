package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The covers of the song that plays and of the next song are in memory before the player draws them. A song that changes while the phone is
 * locked then shows its cover at once when the screen comes back.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerCoverPreloadTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun song(number: Int, colour: Int): Track {
        val audio = File(app.filesDir, "preload-$number.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input ->
            audio.outputStream().use(input::copyTo)
        }
        val cover = File(app.filesDir, "preload-cover-$number.png")
        cover.outputStream().use {
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(colour)
            }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        return Track(
            "local:preload-$number",
            "Preload $number",
            "Preload test",
            localUri = Uri.fromFile(audio).toString(),
            artwork = Uri.fromFile(cover).toString(),
            durationMs = 30_000
        ).also(app.library::save)
    }

    private fun inMemory(address: String?) = address != null &&
        SingletonImageLoader.get(app).memoryCache?.get(MemoryCache.Key(address)) != null

    // Fixes: Cover and audio format missing in the player after unlocking the phone
    @Test fun theCoverOfTheNextSongIsInMemoryBeforeThePlayerShowsIt() {
        val first = song(1, Color.RED)
        val second = song(2, Color.BLUE)
        compose.runOnIdle { SingletonImageLoader.get(app).memoryCache?.clear() }
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }
            model.play(listOf(first, second), 0, "", shuffle = false)
        }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.waitUntil(10_000) { inMemory(second.artwork) }
    }
}
