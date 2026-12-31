package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as a window over the app, on lists that Android wrote on emulators of the checks. */
class ScreenWindowsTest {
    private val app = "io.github.yyan115.opentune.debug"

    private fun over(list: String) = ScreenWindows.overTheApp(list, app)

    /** One window as Android writes it. */
    private fun window(
        title: String,
        owner: String,
        type: String,
        frame: String = "[0,0][320,640]",
        shown: Boolean = true
    ) = """
          Window #0 Window{8e2761a u0 $title}:
            mDisplayId=0 mSession=Session{d67ab6a 1103:u0a10183} mClient=android.os.BinderProxy@dd
            mOwnerUid=10183 showForAllUsers=true package=$owner appop=NONE
            mAttrs={(0,0)(fillxwrap) sim={adjust=pan} ty=$type fmt=TRANSLUCENT
              fl=NOT_FOCUSABLE
            Frames: parent=[0,0][320,640] display=[0,0][320,640] frame=$frame last=$frame
            isOnScreen=$shown
            isVisible=$shown
    """.trimIndent()

    private val activity =
        window("$app/androidx.activity.ComponentActivity", app, "BASE_APPLICATION")
    private val statusBar =
        window("StatusBar", "com.android.systemui", "STATUS_BAR", "[0,0][320,24]")

    private fun list(vararg windows: String) =
        "WINDOW MANAGER WINDOWS (dumpsys window windows)\n" + windows.joinToString("\n")

    /** The list of each version of the checks while the notice of another app lies over the app. */
    private val lists = listOf("29", "33", "36", "37.0").associateWith {
        File("src/test/resources/windows/android-$it.txt").readText()
    }
    private val notice = "Application Not Responding: com.android.settings"

    @Test fun theNoticeThatAnotherAppDoesNotAnswerIsNamedOnEveryVersion() {
        lists.forEach { (version, list) ->
            assertEquals(
                "Android $version",
                listOf(notice to "android"),
                over(list).map { it.title to it.owner }
            )
        }
    }

    @Test fun theAppWithTheBarsOfTheSystemIsFree() {
        lists.forEach { (version, list) ->
            val free = list.split(Regex("""\n(?=\s*Window #)""")).filter { notice !in it }
            assertEquals(
                "Android $version",
                emptyList<ScreenWindow>(),
                over(free.joinToString("\n"))
            )
        }
    }

    @Test fun aListThatShowsNoWindowYetIsReadAgain() {
        val hidden = list(window("InputMethod", "keyboard", "INPUT_METHOD", shown = false))
        val lists = ArrayDeque(listOf(hidden, hidden, list(statusBar, activity)))
        var pauses = 0
        val over = ScreenWindows.overTheApp(app, { pauses++ }) { lists.removeFirst() }
        assertEquals(emptyList<ScreenWindow>(), over)
        assertEquals(2, pauses)
    }

    @Test fun aListThatNeverShowsAWindowIsAnError() {
        val hidden = list(window("InputMethod", "keyboard", "INPUT_METHOD", shown = false))
        var reads = 0
        val error = assertThrows(AssertionError::class.java) {
            val _ = ScreenWindows.overTheApp(app, {}) { hidden.also { reads++ } }
        }
        assertTrue(error.message.orEmpty(), "Android listed no window" in error.message.orEmpty())
        assertEquals(ScreenWindows.READS, reads)
    }

    /** Android 11 shows the app in its list while the display still has the picture from before. */
    @Test fun aListFromAFrozenDisplayIsReadAgain() {
        fun frozen(now: Boolean) =
            list(statusBar, activity) + "\n  mDisplayFrozen=$now windows=1 client=false apps=0"
        val lists = ArrayDeque(listOf(frozen(true), frozen(true), frozen(false)))
        var pauses = 0
        val over = ScreenWindows.overTheApp(app, { pauses++ }) { lists.removeFirst() }
        assertEquals(emptyList<ScreenWindow>(), over)
        assertEquals(2, pauses)
        val error = assertThrows(AssertionError::class.java) {
            val _ = ScreenWindows.overTheApp(app, {}) { frozen(true) }
        }
        assertEquals("Android still shows a picture of the screen from before", error.message)
    }

    @Test fun everyLayerThatIsNoBarAndNoKeyboardCounts() {
        val layers = mapOf(
            "NOTIFICATION_SHADE" to true,
            "VOLUME_OVERLAY" to true,
            "KEYGUARD_DIALOG" to true,
            "APPLICATION_OVERLAY" to true,
            "BASE_APPLICATION" to true,
            "SYSTEM_ERROR" to true,
            "APPLICATION_STARTING" to true,
            "NAVIGATION_BAR" to false,
            "NAVIGATION_BAR_PANEL" to false,
            "INPUT_METHOD" to false,
            "TOAST" to false
        )
        assertEquals(
            layers,
            layers.keys.associateWith {
                over(list(statusBar, window("Something", "com.example", it), activity)).isNotEmpty()
            }
        )
    }

    @Test fun aWindowThatIsNotShownOrLiesUnderTheAppDoesNotCount() {
        val dialog = window("Dialog", "com.example", "BASE_APPLICATION", shown = false)
        val under = window("Launcher", "com.example", "BASE_APPLICATION")
        assertEquals(emptyList<ScreenWindow>(), over(list(dialog, activity, under)))
    }

    @Test fun aDialogOfTheAppItselfDoesNotCount() {
        val dialog = window("Pop-Up Window", app, "APPLICATION_PANEL")
        assertEquals(emptyList<ScreenWindow>(), over(list(statusBar, dialog, activity)))
    }

    @Test fun theToastOfTheAppIsNotTakenForItsScreen() {
        val toast = window("Toast", app, "TOAST")
        val notice = window("Application Error: com.example", "android", "SYSTEM_ALERT")
        assertEquals(1, over(list(toast, notice, activity)).size)
    }

    @Test fun thePictureOfTheStartLiesOverTheScreenOfTheApp() {
        for (owner in listOf(app, "com.android.systemui")) {
            val start = window("Splash Screen $app", owner, "APPLICATION_STARTING")
            assertEquals(
                listOf("Splash Screen $app"),
                over(list(statusBar, start, activity)).map { it.title }
            )
        }
    }

    @Test fun theOpenedShadeOfAndroid10IsTheStatusBarOverTheWholeScreen() {
        val shade = window("StatusBar", "com.android.systemui", "STATUS_BAR")
        assertEquals(listOf("StatusBar"), over(list(shade, activity)).map { it.title })
    }

    @Test fun aListWithoutAWindowIsNoFreeScreen() {
        assertThrows(AssertionError::class.java) { val _ = over("Can't find service: window") }
    }

    @Test fun aTestThatJudgesColoursTakesThePictureThatKnowsWhatLiesOverTheApp() {
        val call = Regex("""\.takeScreenshot\(""")
        val files = listOf("src/androidTest", "src/sharedTest").flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" }.toList()
        }
        assertTrue("Only ${files.size} files found", files.size >= 100)
        assertEquals(
            listOf("DisplayPicture.kt"),
            files.filter { call.containsMatchIn(it.readText()) }.map { it.name }
        )
        // A picture that is judged is never the one that a person looks at.
        val judges = files.filter {
            Regex("""(BottomStrip\.problem|coloursOf)\(""").containsMatchIn(it.readText())
        }
        assertTrue("Only ${judges.size} files judge a picture", judges.size >= 3)
        assertEquals(
            emptyList<String>(),
            judges.filter { "DisplayPicture.asItIs()" in it.readText() }.map { it.name }
        )
    }
}
