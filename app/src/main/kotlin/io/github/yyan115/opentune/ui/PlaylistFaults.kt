package io.github.yyan115.opentune.ui

import android.content.Context
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.problemText

/** Why a playlist of the device was not saved: a song that is gone, or else the storage. */
internal fun Context.playlistNotSaved(error: Exception): String = if (error is ServiceException) {
    problemText(error)
} else {
    getString(R.string.notify_playlist_not_saved)
}
