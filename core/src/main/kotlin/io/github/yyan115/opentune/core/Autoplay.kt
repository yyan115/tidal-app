package io.github.yyan115.opentune.core

/** The state that decides whether a queue that ends goes on with similar music. */
data class AutoplayRules(
    /** The Autoplay setting. */
    val on: Boolean,
    val signedIn: Boolean,
    val offline: Boolean,
    /** Whether tracks that TIDAL marks as AI-generated may play. */
    val aiAllowed: Boolean
)

/**
 * Chooses the music that follows a queue that has ended, as TIDAL's own apps do: songs that
 * resemble the last track. It does not touch a player, so the playback service can use it without a
 * screen.
 */
class Autoplay(
    private val rules: () -> AutoplayRules,
    /** The songs that TIDAL gives for the radio of a track. */
    private val similarTo: suspend (trackId: String) -> List<Track>,
    private val fresh: suspend (tracks: List<Track>, source: String) -> List<Track>,
    private val log: (String) -> Unit
) {
    /**
     * The songs that follow [last], the final track of the queue, when the queue holds the tracks
     * with the ids [queued]. The list is empty when the queue stays as it is, with a line in the
     * log that names the reason. A request that fails throws, so that the caller writes the
     * failure.
     */
    suspend fun after(last: Track, queued: Set<String>): List<Track> {
        val now = rules()
        val stays = when {
            !now.on -> "autoplay is off"
            !now.signedIn -> "no TIDAL account"
            now.offline -> "offline mode is on"
            last.isFile -> "the last song is a local file"
            else -> null
        }
        if (stays != null) {
            log("autoplay skipped: $stays")
            return emptyList()
        }
        val similar = AiContent.playable(similarTo(last.id), rules().aiAllowed)
        return fresh(similar.filterNot { it.id in queued }, "autoplay")
    }
}
