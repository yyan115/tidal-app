package io.github.yyan115.opentune

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.companion.CompanionService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.rules.ExternalResource

/**
 * Gives the stand-in for a watch or a car its access and sends it what to do. The access is taken
 * away when the test ends, also when the test or its preparation failed.
 */
class CompanionApp : ExternalResource() {
    private var allowed = false
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val component
        get() = "${instrumentation.context.packageName}/${CompanionService::class.java.name}"

    @IgnorableReturnValue
    fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use {
                it.readBytes().decodeToString()
            }
        }

    /**
     * Gives notification access and waits for Android to record it, which the player reads when
     * another app connects.
     */
    fun allow() {
        allowed = true
        shell("cmd notification allow_listener $component")
        val end = System.currentTimeMillis() + 20_000
        while (component !in shell("settings get secure enabled_notification_listeners")) {
            check(System.currentTimeMillis() < end) {
                "Android did not record the notification access"
            }
            Thread.sleep(200)
        }
    }

    /**
     * Takes the access away. The car of the stand-in leaves first. It stays connected to the player
     * service after a visit, and a service that another app is connected to does not end when it is
     * stopped, so a later test that ends the service would wait for nothing.
     */
    override fun after() {
        if (!allowed) return
        try {
            check(send("car-leave") == "left") { "The car of the stand-in did not leave" }
        } finally {
            shell("cmd notification disallow_listener $component")
        }
    }

    /**
     * Gives notification access and waits until the answer of the stand-in to "who" is [ready].
     * Android checks the access that it recorded, and the stand-in answers from a process of its
     * own that Android starts for the first command, so the answer does not wait for Android to
     * bind the service of the access. Android 13 gave no answer for a minute and longer on some
     * runs when it did.
     */
    fun connect(ready: (String?) -> Boolean = { it != null }) {
        allow()
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            if (ready(send("who"))) return
            Thread.sleep(200)
        }
        throw AssertionError("The stand-in did not answer within 20 s of its access")
    }

    /** Returns the answer of the stand-in, or null when it gave none. */
    fun send(command: String, text: String? = null): String? {
        val app = instrumentation.targetContext
        val done = CountDownLatch(1)
        var result: String? = null
        // A package that no activity of the tests has started yet is stopped, and Android sends it
        // no broadcast without the first flag. The second flag puts the command among the
        // foreground broadcasts. Android 13 and earlier hand the background broadcasts of all apps
        // to their receivers one after another, and a slow receiver of another app held a command
        // for longer than a test waits.
        val intent = Intent(CompanionService.ACTION)
            .setPackage(instrumentation.context.packageName)
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra("command", command).putExtra("text", text).putExtra("app", app.packageName)
        app.sendOrderedBroadcast(
            intent,
            null,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, received: Intent) {
                    result = resultData
                    done.countDown()
                }
            },
            Handler(Looper.getMainLooper()),
            Activity.RESULT_OK,
            null,
            null
        )
        done.await(15, TimeUnit.SECONDS)
        return result
    }
}
