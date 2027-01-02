package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.test.runner.AndroidJUnitRunner
import io.github.yyan115.opentune.companion.BackdropActivity

/**
 * The runner of the device tests. It starts [DeviceChecks] before any code of the app or of a
 * library runs, and it lets [CheckedRunnerBuilder] build the runner of every test class, so that no
 * test runs without the checks. The first test starts when the app can use the network, over the
 * [BackdropActivity]. It is in the test app only.
 *
 * The run of the Monkey has no backdrop. Its touches can leave the app, and the run counts every
 * app that is in front then, apart from the home screen.
 */
@UnstableApi
class DeviceTestRunner : AndroidJUnitRunner() {
    // Android asks for the application first. The providers of the libraries start after it, and
    // onCreate of this class runs after them.
    override fun newApplication(loader: ClassLoader, name: String, context: Context): Application {
        DeviceChecks.start(this)
        return super.newApplication(loader, name, context)
    }

    /** The runner argument monkey holds the app for a run of the Monkey, see MonkeyHolderTest. */
    private var forTheMonkey = false

    override fun onCreate(arguments: Bundle) {
        forTheMonkey = arguments.getString("monkey") == "true"
        DeviceChecks.turned = arguments.getString("turned")?.let {
            TurnedScreen(targetContext, context.packageName, it.toInt())
        }
        arguments.putString("runnerBuilder", CheckedRunnerBuilder::class.java.name)
        super.onCreate(arguments)
    }

    /** Runs on the thread of the tests and finds and starts them. */
    override fun onStart() {
        val waited = AppNetwork().await()
        Log.i("DeviceTestRunner", "The app can use the network after $waited ms")
        if (!forTheMonkey) {
            BackdropActivity.show(targetContext, context.packageName)
            // On a phone that has just started, the screen of the first test came while Android 14
            // still opened the backdrop. The display then stayed black for the whole test.
            val _ = QuietScreen.settle(1_000, 20_000)
        }
        DeviceChecks.turned?.turn()
        super.onStart()
    }
}
