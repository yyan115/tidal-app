package io.github.yyan115.opentune

import android.content.ComponentName
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit

/**
 * Connects controllers to the player, and releases each of them at the end, also one that did not
 * connect in time. A controller that stays connected keeps the service of the player alive for the
 * tests after this one.
 */
@UnstableApi
class Controllers : AutoCloseable {
    private val connected = mutableListOf<ListenableFuture<MediaController>>()

    fun connect(): MediaController {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val player = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, player).buildAsync()
        connected += future
        return future.get(20, TimeUnit.SECONDS)
    }

    override fun close() = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        connected.forEach(MediaController::releaseFuture)
    }
}
