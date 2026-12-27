package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Release
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/** Opens what a link of TIDAL names, once it is loaded. It is used on the main thread. */
internal class LinkPage(
    private val ui: MutableStateFlow<AppState>,
    private val open: (Release) -> Unit
) {
    /**
     * The link leads somewhere. Its page opens here, so that it is there when its song starts, and
     * only now what lies over the pages closes. A song without an album has no page and only plays.
     */
    fun arrive(release: Release?) {
        ui.update { it.copy(video = null, credits = null, linkArrived = true) }
        release?.let(open)
    }

    /**
     * Whether the page of a link still lies below something that the root draws over it. The answer
     * is yes once. Whoever asks closes all of it, or has just done so for something that was asked
     * for later, such as a tap on a notification. So the link never closes what opened after it, in
     * whatever order the root learns of the two.
     */
    fun takeArrival(): Boolean = ui.getAndUpdate { it.copy(linkArrived = false) }.linkArrived
}
