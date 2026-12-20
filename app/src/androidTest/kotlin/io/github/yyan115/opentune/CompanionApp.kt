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

/** Gives the stand-in for a watch or a car its access and sends it what to do. */
class CompanionApp {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val component
        get() = "${instrumentation.context.packageName}/${CompanionService::class.java.name}"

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
        shell("cmd notification allow_listener $component")
        val end = System.currentTimeMillis() + 20_000
        while (component !in shell("settings get secure enabled_notification_listeners")) {
            check(System.currentTimeMillis() < end) {
                "Android did not record the notification access"
            }
            Thread.sleep(200)
        }
    }
    fun disallow() {
        shell("cmd notification disallow_listener $component")
    }

    /**
     * Gives notification access and waits until the answer of the stand-in to "who" is [ready].
     * Android records the access at once and binds the stand-in a moment later. A stand-in that an
     * earlier test let go can stay unbound after its access is given again, and Android binds it
     * when the access is taken and given once more. So that is done after 10 s without an answer,
     * up to three times.
     */
    fun connect(ready: (String?) -> Boolean = { it != null }) {
        repeat(3) { attempt ->
            if (attempt > 0) disallow()
            allow()
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end) {
                if (ready(send("who"))) return
                Thread.sleep(200)
            }
        }
        throw AssertionError("The stand-in did not answer after its access was given three times")
    }

    /** Returns the answer of the stand-in, or null when it gave none. */
    fun send(command: String, text: String? = null): String? {
        val app = instrumentation.targetContext
        val done = CountDownLatch(1)
        var result: String? = null
        val intent = Intent(CompanionService.ACTION).setPackage(instrumentation.context.packageName)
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
