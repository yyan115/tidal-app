package io.github.yyan115.opentune.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/** The player reads the next song already when this little is left of the one that plays. */
private const val NEXT_IS_READ_MS = 10_000L

/**
 * Takes the address from the songs [ids] that have one, so that the player asks for them anew when
 * it gets them ready: the next song, which it got ready early, and the songs that it has played.
 * The song that plays goes on as it is. Near its end the next one stays as well, because the player
 * reads it already, and a change of it then would break the step to it. [taking] is told which
 * songs have a place that keeps its address, before any address is taken.
 */
@UnstableApi
fun Player.openAnew(ids: Set<String>, taking: (stay: Set<String>) -> Unit) {
    val current = currentMediaItemIndex
    val ending = duration != C.TIME_UNSET && duration - currentPosition < NEXT_IS_READ_MS
    val read = if (ending) nextMediaItemIndex else C.INDEX_UNSET
    val items = currentTimeline.items()
    taking(
        listOfNotNull(items.getOrNull(current), items.getOrNull(read)).map {
            it.mediaId
        }.toSet()
    )
    val queue = items.mapIndexed { place, item ->
        val stays = place == current || place == read || item.mediaId !in ids
        if (stays || item.localConfiguration == null) item else item.withoutAddress()
    }
    if (queue.indices.any { queue[it] !== items[it] }) changeQueue(queue, current, items)
}

private fun MediaItem.withoutAddress() = buildUpon().setUri(null as Uri?).setTag(null).build()
