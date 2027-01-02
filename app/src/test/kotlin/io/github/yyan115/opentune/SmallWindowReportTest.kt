package io.github.yyan115.opentune

import android.app.ActivityManager
import android.os.Build
import android.os.IBinder
import android.window.TrustedPresentationThresholds
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.ui.enterVideoPip
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.function.Consumer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAppTask
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers

/**
 * Android can go on reporting the small window after the app is back at full size. A video then has
 * its buttons, and leaving the app pauses it as at any other time.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class SmallWindowReportTest {
    private val screen = createAndroidComposeRule<ComponentActivity>()
    private val stage = VideoStage(screen)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(screen).around(stage)

    private fun buttons() = screen.onAllNodes(hasContentDescription("Close video"))
        .fetchSemanticsNodes().isNotEmpty()

    /** A tap on the video brings its buttons back when they are hidden. */
    private fun tapForTheButtons() {
        if (!buttons()) screen.onNodeWithTag("video-player").performClick()
    }

    /** The activity reports the small window, and Android never says that it is gone. */
    private fun reportTheSmallWindow() {
        val _ = screen.activityRule.scenario.onActivity { it.enterVideoPip() }
    }

    // Fixes: Music video without buttons after the screen turned on the way to the small window
    @Test fun aVideoThatOpensAfterAStaleReportHasItsButtons() {
        reportTheSmallWindow()
        stage.open()
        stage.untilItPlays()
        tapForTheButtons()
        assertEquals("The button that closes the video", true, buttons())
    }

    // Fixes the kind (table): Music video without buttons after the screen turned on the way to the small window
    @Test fun aVideoHasItsButtonsHoweverTheReportWentStale() {
        val ways = mapOf(
            "before the video opened" to {
                reportTheSmallWindow()
                stage.open()
            },
            "while it played" to {
                stage.open()
                stage.untilItPlays()
                stage.shrink(stops = false)
                stage.turn(on = false)
                stage.turn(on = true)
            }
        )
        val without = ways.filterValues { way ->
            way()
            stage.until("the video") { stage.state != null }
            tapForTheButtons()
            !buttons()
        }.keys
        assertEquals(emptySet<String>(), without)
    }

    private fun onAndroid14(act: () -> Unit) = onAndroid(34, act)

    /** Runs [act] as on that version. The build machine has Android 16, which needs no help. */
    private fun onAndroid(asVersion: Int, act: () -> Unit) {
        val version = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", asVersion)
        try {
            act()
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", version)
        }
    }

    /** The task of the screen from now on, which knows whether it was moved to the front. */
    private fun watchedTask(): ShadowAppTask {
        val task = ShadowAppTask.newInstance()
        val _ = screen.activityRule.scenario.onActivity {
            val info = ActivityManager.RecentTaskInfo()
            info.taskId = it.taskId
            Shadow.extract<ShadowAppTask>(task).setTaskInfo(info)
            shadowOf(it.getSystemService(ActivityManager::class.java)).setAppTasks(listOf(task))
        }
        return Shadow.extract(task)
    }

    /** Whether the task of the screen is moved to the front while [way] brings the screen back. */
    private fun movesItsTaskToTheFront(way: () -> Unit): Boolean {
        val task = watchedTask()
        way()
        screen.waitForIdle()
        return task.hasMovedToFront()
    }

    private fun shareTheDisplay() {
        val _ = screen.activityRule.scenario.onActivity { shadowOf(it).setInMultiWindowMode(true) }
    }

    /** Sends the report of Android 15 to whoever listens for it, who has to be there. */
    private fun reportTheDisplayShows(whole: Boolean) {
        screen.waitForIdle()
        screen.runOnIdle {
            assertEquals(1, ShadowDisplayReports.listeners.size)
            ShadowDisplayReports.listeners.forEach { it.accept(whole) }
        }
        screen.waitForIdle()
    }

    private fun leaveAndComeBack() {
        stage.turn(on = false)
        stage.turn(on = true)
    }

    // Fixes: Black screen on Android 14 and 15 after reopening the app while a video moves into the small window
    @Test fun aVideoScreenThatComesBackDrawsItsTaskInItsPlace() = onAndroid14 {
        stage.open()
        stage.untilItPlays()
        assertTrue(movesItsTaskToTheFront(::leaveAndComeBack))
    }

    // Fixes the kind (table): Black screen on Android 14 and 15 after reopening the app while a video moves into the small window
    @Test fun aVideoScreenDrawsItsTaskInItsPlaceHoweverItComesBack() = onAndroid14 {
        stage.open()
        stage.untilItPlays()
        val ways = mapOf(
            "from another screen" to ::leaveAndComeBack,
            "from the small window" to {
                stage.shrink(stops = false)
                leaveAndComeBack()
            },
            "from a stale report of the small window" to {
                reportTheSmallWindow()
                leaveAndComeBack()
            },
            // Android counts the small window as a shared screen as well.
            "from a stale report of the small window as a shared screen" to {
                reportTheSmallWindow()
                shareTheDisplay()
                leaveAndComeBack()
            }
        )
        val left = ways.filterValues { !movesItsTaskToTheFront(it) }.keys
        assertEquals(emptySet<String>(), left)
    }

    // Fixes: Black screen on Android 14 and 15 after reopening the app while a video moves into the small window
    @Test fun aVideoScreenDrawsItsTaskInItsPlaceAgainOnceAndroidHasMoved() = onAndroid14 {
        stage.open()
        stage.untilItPlays()
        leaveAndComeBack()
        screen.waitForIdle()
        val task = watchedTask()
        stage.pass(4_000)
        assertTrue(task.hasMovedToFront())
    }

    @Test fun onlyAndroid14And15MoveTheTaskOfAVideoScreen() {
        stage.open()
        stage.untilItPlays()
        val moved = (33..37).filter { version ->
            var moves = false
            onAndroid(version) { moves = movesItsTaskToTheFront(::leaveAndComeBack) }
            moves
        }
        assertEquals(listOf(34, 35), moved)
    }

    @Test fun aVideoScreenThatSharesTheDisplayIsLeftAsItIs() = onAndroid14 {
        stage.open()
        stage.untilItPlays()
        shareTheDisplay()
        assertFalse(movesItsTaskToTheFront(::leaveAndComeBack))
    }

    @Config(shadows = [ShadowDisplayReports::class])
    @Test
    fun aVideoScreenThatAndroidReportsWholeIsNotAskedAgain() = onAndroid(35) {
        stage.open()
        stage.untilItPlays()
        reportTheDisplayShows(whole = true)
        leaveAndComeBack()
        screen.waitForIdle()
        val task = watchedTask()
        stage.pass(4_000)
        assertFalse(task.hasMovedToFront())
    }

    @Config(shadows = [ShadowDisplayReports::class])
    @Test
    fun aVideoScreenThatAndroidReportsCutLaterAsksAgain() = onAndroid(35) {
        stage.open()
        stage.untilItPlays()
        reportTheDisplayShows(whole = true)
        stage.pass(4_000)
        val task = watchedTask()
        reportTheDisplayShows(whole = false)
        stage.pass(4_000)
        assertTrue(task.hasMovedToFront())
    }

    @Test fun aVideoScreenThatIsLeftAgainDoesNotBringItselfBack() = onAndroid14 {
        stage.open()
        stage.untilItPlays()
        leaveAndComeBack()
        screen.waitForIdle()
        val task = watchedTask()
        stage.turn(on = false)
        stage.pass(4_000)
        assertFalse(task.hasMovedToFront())
    }

    /** Whether a clear task was asked for since the last question. */
    private fun clearTaskAsked(): Boolean {
        var asked = false
        val _ = screen.activityRule.scenario.onActivity { activity ->
            asked = generateSequence { shadowOf(activity).nextStartedActivity }.toList()
                .any { it.component?.className == CLEAR_TASK }
        }
        return asked
    }

    /** Whether a clear task is opened over the video screen that [way] brings back. */
    private fun opensAClearTask(way: () -> Unit): Boolean {
        val _ = clearTaskAsked()
        way()
        stage.pass(3_000)
        return clearTaskAsked()
    }

    private fun intoTheSmallWindowAndBack() {
        reportTheSmallWindow()
        leaveAndComeBack()
    }

    private fun opensAfterTheSmallWindow(version: Int): Boolean {
        var opens = false
        onAndroid(version) { opens = opensAClearTask(::intoTheSmallWindowAndBack) }
        return opens
    }

    @Config(shadows = [ShadowDisplayReports::class])
    // Fixes: Black screen on Android 16 after reopening the app while a video moves into the small window
    @Test
    fun aVideoScreenThatStaysCutOnAndroid16OpensAClearTask() = onAndroid(36) {
        stage.open()
        stage.untilItPlays()
        assertTrue(opensAClearTask(::intoTheSmallWindowAndBack))
    }

    @Config(shadows = [ShadowDisplayReports::class])
    @Test
    fun aVideoScreenThatAndroid16ShowsWholeOpensNoClearTask() = onAndroid(36) {
        stage.open()
        stage.untilItPlays()
        assertFalse(
            opensAClearTask {
                intoTheSmallWindowAndBack()
                reportTheDisplayShows(whole = true)
            }
        )
    }

    @Config(shadows = [ShadowDisplayReports::class])
    @Test
    fun aVideoScreenThatWasNotSmallOpensNoClearTask() = onAndroid(36) {
        stage.open()
        stage.untilItPlays()
        assertFalse(opensAClearTask(::leaveAndComeBack))
    }

    @Config(shadows = [ShadowDisplayReports::class])
    @Test
    fun aVideoScreenThatIsLeftAgainOpensNoClearTask() = onAndroid(36) {
        stage.open()
        stage.untilItPlays()
        assertFalse(
            opensAClearTask {
                intoTheSmallWindowAndBack()
                screen.waitForIdle()
                stage.turn(on = false)
            }
        )
    }

    @Config(shadows = [ShadowDisplayReports::class])
    // Fixes the kind (table): Black screen on Android 16 after reopening the app while a video moves into the small window
    @Test
    fun onlyAndroid16OpensAClearTask() {
        stage.open()
        stage.untilItPlays()
        assertEquals(listOf(36), (33..37).filter(::opensAfterTheSmallWindow))
    }

    @Config(shadows = [ShadowDisplayReports::class])
    @Test
    fun aClearTaskWaitsForAndroidToBringTheAppBack() = onAndroid(36) {
        stage.open()
        stage.untilItPlays()
        val _ = clearTaskAsked()
        intoTheSmallWindowAndBack()
        screen.waitForIdle()
        stage.pass(1_000)
        assertFalse(clearTaskAsked())
        stage.pass(1_000)
        assertTrue(clearTaskAsked())
    }

    @Test fun leavingTheAppWithAStaleReportPausesTheVideo() {
        reportTheSmallWindow()
        stage.open()
        stage.untilItPlays()
        stage.turn(on = false)
        stage.turn(on = true)
        stage.pass(2_000)
        assertFalse("The video was paused when the app was left", stage.state?.playing == true)
    }
}

/** The screen with nothing to see, by its name, as the test reads what was asked for. */
private const val CLEAR_TASK = "io.github.yyan115.opentune.ui.ClearTaskActivity"

/** Keeps whoever listens for the report of Android 15, which the build machine never sends. */
@Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false)
class ShadowDisplayReports : ShadowWindowManagerImpl() {
    @Implementation
    fun registerTrustedPresentationListener(
        window: IBinder,
        thresholds: TrustedPresentationThresholds,
        executor: Executor,
        listener: Consumer<Boolean>
    ) {
        listeners += listener
    }

    @Implementation
    fun unregisterTrustedPresentationListener(listener: Consumer<Boolean>) {
        listeners -= listener
    }

    companion object {
        val listeners = CopyOnWriteArrayList<Consumer<Boolean>>()
    }
}
