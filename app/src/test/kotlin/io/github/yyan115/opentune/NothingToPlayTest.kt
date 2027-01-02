package io.github.yyan115.opentune

import android.app.Notification
import android.app.Service
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.playback.NowPlayingWidget
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService

/**
 * A press on the widget starts the player with the promise that it moves to the foreground, and
 * Android ends an app that breaks it, also when there is nothing to play.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [NothingToPlayTest.ServiceOfAndroid13::class])
class NothingToPlayTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    @Before fun forget() {
        ServiceOfAndroid13.moves = 0
        ServiceOfAndroid13.inForeground = false
        ServiceOfAndroid13.endedItself = false
    }

    private fun savedQueue() = stage.app
        .getSharedPreferences("playback", Context.MODE_PRIVATE).getString("queue", null)

    private fun pressPlayOnTheWidget() {
        val sent = shadowOf(stage.app)
        var old = sent.nextStartedService
        while (old != null) old = sent.nextStartedService
        val views = NowPlayingWidget.views(stage.app).apply(stage.app, FrameLayout(stage.app))
        val _ = views.findViewById<View>(R.id.widget_play).performClick()
        stage.start(checkNotNull(sent.nextStartedService) { "The press sent nothing" })
    }

    @Test fun aPressWithAQueueThatWasEmptiedKeepsThePromiseOfTheForeground() {
        stage.play(stage.songs(1))
        assertTrue("A song plays in the foreground", ServiceOfAndroid13.inForeground)
        stage.model.stopPlayback()
        stage.until("the player left the foreground and saved no queue") {
            !ServiceOfAndroid13.inForeground && savedQueue() == "[]"
        }
        val before = ServiceOfAndroid13.moves

        pressPlayOnTheWidget()

        stage.until("the press is handled") { ServiceOfAndroid13.endedItself }
        assertTrue(
            "The player ended without a move to the foreground",
            ServiceOfAndroid13.moves > before
        )
    }

    /**
     * The service as Android 10 to 13 run it: it keeps its type of the foreground when it leaves
     * the foreground. Android 14 and later set the type to zero there.
     */
    @Implements(Service::class)
    class ServiceOfAndroid13 : ShadowService() {
        private var type = 0

        @Implementation
        public override fun startForeground(
            id: Int,
            notification: Notification,
            foregroundServiceType: Int
        ) {
            type = foregroundServiceType
            moves++
            inForeground = true
            super.startForeground(id, notification, foregroundServiceType)
        }

        @Implementation
        public override fun stopForeground(flags: Int) {
            inForeground = false
            super.stopForeground(flags)
        }

        @Implementation
        public override fun stopSelf() {
            endedItself = true
            super.stopSelf()
        }

        @Implementation
        public override fun getForegroundServiceType(): Int = type

        companion object {
            var moves = 0
            var inForeground = false
            var endedItself = false
        }
    }
}
