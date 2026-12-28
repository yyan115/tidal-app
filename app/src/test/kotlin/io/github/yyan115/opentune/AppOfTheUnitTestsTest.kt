package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.launch
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** An app whose work at its start takes its time. */
@UnstableApi
class SlowlyStartingApp : AppOfTheUnitTests() {
    @Volatile var started = false

    override fun startMore() {
        val _ = background.launch {
            Thread.sleep(300)
            started = true
        }
    }
}

@UnstableApi
@RunWith(AndroidJUnit4::class)
class AppOfTheUnitTestsTest {
    @Test
    @Config(application = SlowlyStartingApp::class)
    fun theWorkAtTheStartOfTheAppEndsBeforeTheTestBegins() {
        val app = ApplicationProvider.getApplicationContext<SlowlyStartingApp>()
        assertTrue("The app still starts when the test begins", app.started)
    }

    @Test fun noAppOfATestStaysInTheHandlerOfTheProcess() {
        val app = ApplicationProvider.getApplicationContext<AppOfTheUnitTests>()
        val _ = startedAgain(app, app.baseContext) {}
        app.onTerminate()
        assertSame(app.earlierHandler, Thread.getDefaultUncaughtExceptionHandler())
    }

    @Test fun theWorkOfTheAppEndsBeforeTheTestDoes() {
        val app = ApplicationProvider.getApplicationContext<AppOfTheUnitTests>()
        var done = false
        val _ = app.background.launch {
            Thread.sleep(300)
            done = true
        }
        app.onTerminate()
        assertTrue("The work goes on after the end of the test", done)
    }
}
