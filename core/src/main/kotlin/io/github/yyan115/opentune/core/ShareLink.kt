package io.github.yyan115.opentune.core

/** The links that the app hands to other apps when the listener shares something. */
object ShareLink {
    /**
     * The link to a track. It is the form that TIDAL's own apps share: its page lets the receiver open the track in TIDAL or in another streaming
     * service of their choice.
     */
    fun track(id: String): String = "https://tidal.com/track/$id/u"
}
