package io.github.yyan115.opentune

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.NowPlayingWidget
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource

/**
 * The widget of the app on a home screen while a test runs. The app loads a cover only for a widget
 * that is there.
 */
@androidx.media3.common.util.UnstableApi
class PlacedWidget : ExternalResource() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var host: AppWidgetHost

    /** Runs [command] and waits until it has ended. */
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)
    ).use { it.readBytes() }

    override fun before() {
        // The package may then put its own widget on a home screen, which is this host.
        val _ = shell("appwidget grantbind --package ${context.packageName} --user 0")
        host = AppWidgetHost(context, HOST)
        val widget = ComponentName(context, NowPlayingWidget::class.java)
        val manager = AppWidgetManager.getInstance(context)
        awaitTheSystem(manager, widget)
        assertTrue(
            "The widget is not placed",
            manager.bindAppWidgetIdIfAllowed(host.allocateAppWidgetId(), widget)
        )
    }

    /** Android learns of the widget of an app that was just installed a moment later. */
    private fun awaitTheSystem(manager: AppWidgetManager, widget: ComponentName) {
        val end = SystemClock.elapsedRealtime() + 60_000
        while (
            manager.getInstalledProvidersForPackage(context.packageName, null)
                .none { it.provider == widget }
        ) {
            check(SystemClock.elapsedRealtime() < end) { "Android does not know the widget" }
            Thread.sleep(50)
        }
    }

    override fun after() {
        host.deleteHost()
        val _ = shell("appwidget revokebind --package ${context.packageName} --user 0")
    }

    private companion object {
        const val HOST = 1
    }
}
