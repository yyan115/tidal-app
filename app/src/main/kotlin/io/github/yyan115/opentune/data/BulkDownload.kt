package io.github.yyan115.opentune.data

/** A page that downloads many songs at once asks first, so that one tap does not queue fifty. */
object BulkDownload {
    /** A download of more songs than this asks before it starts. */
    const val CONFIRM_ABOVE = 10

    fun needsConfirmation(count: Int) = count > CONFIRM_ABOVE

    /**
     * The tracks of [tracks] that a download of the whole list fetches: those of TIDAL that are
     * not on the device and that may play.
     */
    fun pending(
        tracks: List<io.github.yyan115.opentune.core.Track>,
        aiAllowed: Boolean
    ): List<io.github.yyan115.opentune.core.Track> =
        io.github.yyan115.opentune.core.AiContent.playable(tracks, aiAllowed).filterNot {
            it.onDevice || it.isFile
        }
}
