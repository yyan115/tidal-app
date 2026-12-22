package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.test.runner.AndroidJUnitRunner

/**
 * The runner of the device tests. It starts [DeviceChecks] before any code of the app or of a
 * library runs, and it lets [CheckedRunnerBuilder] build the runner of every test class, so that no
 * test runs without the checks. It is in the test app only.
 */
@UnstableApi
class DeviceTestRunner : AndroidJUnitRunner() {
    // Android asks for the application first. The providers of the libraries start after it, and
    // onCreate of this class runs after them.
    override fun newApplication(loader: ClassLoader, name: String, context: Context): Application {
        DeviceChecks.start(this)
        return super.newApplication(loader, name, context)
    }

    override fun onCreate(arguments: Bundle) {
        arguments.putString("runnerBuilder", CheckedRunnerBuilder::class.java.name)
        super.onCreate(arguments)
    }
}
