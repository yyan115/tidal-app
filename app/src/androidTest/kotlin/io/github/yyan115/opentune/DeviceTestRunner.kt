package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import leakcanary.AppWatcher
import leakcanary.LeakCanary
import leakcanary.RootViewWatcher
import shark.AndroidReferenceMatchers
import shark.LibraryLeakReferenceMatcher
import shark.ReferencePattern

/**
 * The runner of the device tests. It prepares the app for the checks that every device test
 * passes, which are in [DeviceChecks]:
 * - StrictMode starts before the app does, so that its policies hold from the first line of the
 *   app on the main thread.
 * - Every test class runs through [CheckedTestRunner], which wraps each test in the checks.
 * - LeakCanary watches the activities, the view models and the services of the app.
 *
 * It lives in the test app only, so the release app has none of this.
 */
class DeviceTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        // AndroidJUnit4 reads the runner of its tests from this property.
        System.setProperty("android.junit.runner", CheckedTestRunner::class.java.name)
        super.onCreate(arguments)
        // Instrumentation.onCreate runs on the main thread, and the app is created after it ends.
        // The policies start after the runner has read its own files.
        StrictChecks.install()
    }

    override fun callApplicationOnCreate(app: Application) {
        super.callApplicationOnCreate(app)
        // The watchers listen to the app under test. LeakCanary itself reads its texts and settings
        // from the resources of the application that it is given, and they are in the test app. The
        // watcher of windows reads them from the resources of the app under test, which do not
        // hold them, and the checks do not need it.
        AppWatcher.manualInstall(
            application = TestAppResources(app, context.resources),
            watchersToInstall = AppWatcher.appDefaultWatchers(app).filterNot {
                it is RootViewWatcher
            }
        )
        LeakCanary.config = LeakCanary.config.copy(
            referenceMatchers = AndroidReferenceMatchers.appDefaults + androidLeaks
        )
    }

    /** The app under test, with the resources of the test app, which hold those of LeakCanary. */
    private class TestAppResources(app: Application, private val own: Resources) : Application() {
        init {
            attachBaseContext(app)
        }

        override fun getResources(): Resources = own

        override fun getApplicationContext(): Context = this
    }

    private companion object {
        /**
         * What Android holds on to for a few seconds after an activity ends. LeakCanary reports it
         * as a library leak, which does not fail a test.
         */
        val androidLeaks = listOf(
            LibraryLeakReferenceMatcher(
                pattern = ReferencePattern.InstanceFieldPattern(
                    "com.android.internal.jank.InteractionJankMonitor\$Configuration",
                    "mContext"
                ),
                description = "The jank monitor of Android keeps the window of an activity until " +
                    "its trace ends, a few seconds after the activity."
            ),
            // The fault of Android 12 and earlier that androidx/media#70 describes.
            LibraryLeakReferenceMatcher(
                pattern = ReferencePattern.InstanceFieldPattern(
                    "android.service.media.MediaBrowserService\$ServiceBinder",
                    "this\$0"
                ),
                description = "The system keeps the binder of a media browser after its service " +
                    "ended, and the binder keeps the service. Android 13 fixed it.",
                patternApplies = { Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU }
            )
        )
    }
}
