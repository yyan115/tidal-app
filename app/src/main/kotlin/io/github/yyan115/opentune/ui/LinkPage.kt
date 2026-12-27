package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Release
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * What a link of TIDAL names. A song without an album has no [release], and only plays. The
 * windows stood at [mark] when it was tapped.
 */
data class LinkArrival(val release: Release?, val mark: Int)

/**
 * Opens what a link of TIDAL names, as soon as it is loaded. While the listener is working on
 * something over the pages, its page waits until they close it. It is used on the main thread.
 */
internal class LinkPage(
    private val ui: MutableStateFlow<AppState>,
    private val open: (Release) -> Unit
) {
    /** The windows over the pages, from the first tap on a link on. */
    private var windows: Windows? = null

    /** Where the windows stood at the tap on the link that loads now. */
    private var mark = 0

    /**
     * A link was tapped. A page that waits goes on waiting until this link leads somewhere, so that
     * one which leads nowhere takes nothing away.
     */
    fun tapped(windows: Windows) {
        this.windows = windows
        mark = windows.mark()
    }

    /** The link leads somewhere. A page that waited gives way to it. */
    fun arrive(release: Release?) {
        ui.update { it.copy(waitingLink = LinkArrival(release, mark)) }
        openWaiting()
    }

    /**
     * Opens the page that waits, unless the listener is still working on something. The page opens
     * here, so that it is there when its song starts, and only now what lies over the pages closes.
     */
    fun openWaiting() {
        val link = ui.value.waitingLink ?: return
        val busy = windows?.inUse(link.mark) == true
        // A song without an album has no page that could wait. It only plays.
        if (busy && link.release != null) return
        drop()
        if (busy) return
        windows?.closeAll()
        ui.update { it.copy(video = null, credits = null, linkArrived = true) }
        link.release?.let(open)
    }

    /** Forgets a link that waits, because the listener has asked for something else since. */
    fun drop() {
        ui.update { it.copy(waitingLink = null) }
    }

    /**
     * Whether the page of a link still lies below something that the root draws over it. The answer
     * is yes once. Whoever asks closes all of it, or has just done so for something that was asked
     * for later, such as a tap on a notification. So the link never closes what opened after it, in
     * whatever order the root learns of the two.
     */
    fun takeArrival(): Boolean = ui.getAndUpdate { it.copy(linkArrived = false) }.linkArrived
}
