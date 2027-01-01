package io.github.yyan115.opentune.data

import android.net.ConnectivityManager
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp

/**
 * The network of a run of the downloads, which follows the rule that its job was queued with.
 *
 * Android starts a job on a network of its rule and stops it when that network goes, but the stop
 * does not always arrive. Android 12 and later refuse the notification of a job that starts while
 * the app is in the background. WorkManager has marked the job as one with a notification by then,
 * and it ignores every stop of such a job. So the run asks for the network before each song, and
 * [interrupt] is called when the network goes in the middle of one.
 */
@UnstableApi
class DownloadNetwork(
    app: OpenTuneApp,
    private val wifiOnly: Boolean,
    private val interrupt: () -> Unit
) : AutoCloseable {
    private val manager = app.getSystemService(ConnectivityManager::class.java)
    private val watch = app.downloads.network
    private val changed = ::hear

    @Volatile private var fitted = false

    /** Whether the network went away since [fits] was asked. */
    @Volatile var lost = false
        private set

    /**
     * Whether the network of the rule was there and went away. A network that Android only blocks
     * for the app did not go, and a job that waits for it can begin at once.
     */
    val went: Boolean get() = fitted && !watch.blocked

    /** What the run waits for, for the debug log. */
    val missing get() = if (wifiOnly) "no unmetered network" else "no network"

    init {
        watch.listen(changed)
    }

    /**
     * Whether the network that Android uses now allows a download. Android can name a network for a
     * moment after it told that the network is gone, and a transfer can break off before it tells.
     * So what it told and what it answers both have to fit.
     */
    fun fits(): Boolean {
        lost = false
        val fits = allows(wifiOnly)
        if (fits) fitted = true
        return fits
    }

    /** Whether what Android told last and what it answers now both fit the rule [wifiOnly]. */
    fun allows(wifiOnly: Boolean): Boolean {
        if (!watch.allows(wifiOnly)) return false
        val now = manager.activeNetwork
        val asked = try {
            manager.getNetworkCapabilities(now)
        } catch (refused: SecurityException) {
            //noinspection SilentCatch: Android refuses it to the app, see capabilitiesOf
            // What Android told the watch counts. Until it tells, a download that may use any
            // network goes on while there is one.
            watch.last ?: return !wifiOnly && now != null
        }
        return DownloadRequests.allows(asked, wifiOnly)
    }

    private fun hear() {
        if (watch.allows(wifiOnly)) return
        lost = true
        interrupt()
    }

    override fun close() = watch.ignore(changed)
}
