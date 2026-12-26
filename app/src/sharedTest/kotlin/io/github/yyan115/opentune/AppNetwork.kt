package io.github.yyan115.opentune

import android.os.SystemClock
import java.io.IOException
import java.net.InetAddress

/**
 * Waits until Android lets the app use the network. Android decides that anew when the process of
 * an app starts, and tells its network service a moment later. On a busy emulator that took more
 * than three seconds. Until then even the name localhost is unknown to the app, and every test with
 * a server on the device fails at its start.
 *
 * Only the process of the app can ask. Android 15 and later keep the network from an app that has
 * no process in front, so a command with the rights of the app would never get an answer.
 */
internal class AppNetwork(
    private val limitMs: Long = 60_000,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val pause: (Long) -> Unit = Thread::sleep,
    private val ask: () -> Unit = { val _ = InetAddress.getByName("localhost") }
) {
    /** The milliseconds until the app could use the network. It fails when the limit is over. */
    fun await(): Long {
        val began = now()
        while (true) {
            try {
                ask()
                return now() - began
            } catch (blocked: IOException) {
                check(now() - began < limitMs) {
                    "Android has not let the app use the network within $limitMs ms: $blocked"
                }
            }
            pause(100)
        }
    }
}
