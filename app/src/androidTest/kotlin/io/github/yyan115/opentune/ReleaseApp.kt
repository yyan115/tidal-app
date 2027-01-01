package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * The app that is released, as scripts/check_release_app.sh has installed it beside the debug app
 * of the tests, without data and with the fake TIDAL at the addresses of TIDAL. The process of the
 * tests is the one of the debug app, and it reaches the release app only from outside.
 *
 * A test fails as well when the release app ended with a crash, or when it asked TIDAL for
 * something that the fake does not know. Without the runner argument releaseApp the tests are
 * skipped, before anything else starts.
 */
@UnstableApi
class ReleaseApp : TestRule {
    val app = AppFromOutside("io.github.yyan115.opentune")
    val tidal = FakeTidal(signedIn = false)
    val network = TidalOnTheNetwork(tidal, { file("server.der") }, { file("server-key.der") })

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** A file that the script has put on the emulator. */
    private fun file(name: String): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand("cat $FOLDER/$name")
    ).use { it.readBytes() }

    override fun apply(base: Statement, description: Description): Statement {
        val test = object : Statement() {
            override fun evaluate() {
                stock()
                answerToTheSignIn(false)
                val began = app.shell("date +%s")
                try {
                    app.shell("input keyevent KEYCODE_HOME")
                    app.clear()
                    base.evaluate()
                    assertEquals("Requests without an answer", emptyList<String>(), network.unknown)
                } catch (failure: Throwable) {
                    app.keep("failed")
                    throw AssertionError("${failure.message}${crashes(began)}", failure)
                } finally {
                    app.shell("am force-stop ${app.name}")
                    answerToTheSignIn(true)
                }
                assertEquals("Crashes of the release app", "", crashes(began))
            }
        }
        val whole = RuleChain.outerRule(tidal).around(network).apply(test, description)
        return object : Statement() {
            override fun evaluate() {
                assumeTrue(
                    "The release app is checked by scripts/check_release_app.sh",
                    InstrumentationRegistry.getArguments().getString("releaseApp") == "true"
                )
                whole.evaluate()
            }
        }
    }

    /** Gives the account music, two saved songs among it, with the covers under their names. */
    private fun stock() {
        MadeUpTidal(tidal).stock()
        tidal.rewrite = null
        tidal.slow = null
        tidal.tracks.clear()
        tidal.tracks.addAll(listOf(2, 3))
    }

    /** The crashes of the release app since [began], a time in seconds. */
    private fun crashes(began: String): String {
        val log = app.shell("logcat -b crash -d -v brief -T $began.000")
        return if ("Process: ${app.name}," in log) "\n$log" else ""
    }

    /**
     * The debug app takes the address of the answer to a sign-in as well. Android would ask the
     * listener which of the two apps is meant, and a phone has only one.
     */
    private fun answerToTheSignIn(takes: Boolean) {
        val context = instrumentation.targetContext
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, MainActivity::class.java),
            if (takes) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            },
            PackageManager.DONT_KILL_APP
        )
    }

    /** Opens the app for the first time, signs in with the browser and comes to Home. */
    fun signIn() {
        app.open()
        app.press("Sign in to TIDAL")
        app.press("Continue")
        val _ = app.waitFor("The Hits")
    }

    companion object {
        /** Where scripts/check_release_app.sh puts the files of a run. */
        const val FOLDER = "/data/local/tmp/release-app"
    }
}
