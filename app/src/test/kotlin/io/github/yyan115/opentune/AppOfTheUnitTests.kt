package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.util.ReflectionHelpers

/**
 * The app of the unit tests, which robolectric.properties names. Each test starts an app of its
 * own, and the app begins to look after its downloads in the background. On a busy machine that
 * work met the test at two ends, and the next test failed with its error:
 * - It began after the test had put songs into the download queue, and asked for the WorkManager,
 *   which only some tests start. So it ends before the test begins.
 * - It began after Robolectric had taken the preferences and the databases of Android away. So all
 *   work ends before the test does.
 *
 * Nothing keeps an app after its test either. Every app takes over the handler of the failures
 * that nobody catches, which keeps the one before it. So the handler of the process would keep
 * every app of every test, each with the thread of its debug log, until the memory is full. The
 * same is true of the listeners for the route of a track, which the stand-in of Robolectric keeps
 * for the whole process: each one holds a player with its queue, and the app of that player.
 */
@UnstableApi
open class AppOfTheUnitTests : OpenTuneApp() {
    /** The handler that was there before this app, which the end of the test puts back. */
    var earlierHandler: Thread.UncaughtExceptionHandler? = null
        private set

    override fun onCreate() {
        earlierHandler = Thread.getDefaultUncaughtExceptionHandler()
        super.onCreate()
        startMore()
        endWork("the start of the app")
    }

    /** Work that an app of a test begins at its start as well. */
    protected open fun startMore() = Unit

    /** Robolectric calls this after each test, before it takes anything away. */
    override fun onTerminate() {
        endWork("the test")
        super.onTerminate()
        // The apps that the test made by hand chain onto this one, and go with it.
        Thread.setDefaultUncaughtExceptionHandler(earlierHandler)
        routeListeners().clear()
    }

    /** Work that never ends fails the test that it belongs to, and not the next one. */
    private fun endWork(of: String) = check(AppThreads.awaitFree(LIMIT_MS)) {
        "The work of $of has not ended after $LIMIT_MS ms. The log names the threads."
    }

    private companion object {
        // The longest wait of all unit tests was 0.9 seconds.
        const val LIMIT_MS = 30_000L
    }
}

/** The listeners for the route of a track, which the reset of Robolectric leaves where they are. */
internal fun routeListeners(): MutableCollection<*> =
    ReflectionHelpers.getStaticField(ShadowAudioTrack::class.java, "onRoutingChangedListeners")
