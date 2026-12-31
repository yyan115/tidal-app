package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.SavedTracks
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.withKept
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A list of the account as the phone shows it, and whether TIDAL sent the whole of it. */
internal class AccountList<T>(val items: List<T>, val whole: Boolean)

/**
 * The list that [load] gets from TIDAL. When an entry of the answer is left out, what [kept] holds
 * and the answer does not stays, so that nothing is taken away on the phone. [key] names an item.
 */
internal suspend fun <T> accountList(
    kept: () -> List<T>,
    key: (T) -> Any,
    load: suspend (onGap: () -> Unit) -> List<T>
): AccountList<T> {
    var whole = true
    val answer = load { whole = false }
    return AccountList(if (whole) answer else withKept(answer, kept(), key), whole)
}

/** [accountList] of releases, which their number names. */
internal suspend fun releaseList(
    kept: () -> List<Release>,
    load: suspend (onGap: () -> Unit) -> List<Release>
) = accountList(kept, Release::id, load).items

/**
 * The saved songs of [account] as [load] gets them from TIDAL, stored for the next start. A song
 * that was removed from them in another app stops being shown as saved, which a list with an
 * entry left out says nothing of.
 */
@UnstableApi
internal suspend fun OpenTuneApp.savedSongs(
    account: String,
    kept: List<Track>,
    load: suspend (onGap: () -> Unit) -> List<Track>
): List<Track> {
    val saved = accountList({ kept }, Track::id, load)
    withContext(Dispatchers.IO) {
        library.cache(account, "favorites", JsonCodec.encodeTracks(saved.items))
        val removed = SavedTracks.removedElsewhere(
            library.favorites(),
            saved.items,
            library.pendingFavorites(account)
        )
        if (saved.whole && removed.isNotEmpty()) library.clearFavorites(removed.map(Track::id))
    }
    return saved.items
}
