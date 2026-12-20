package io.github.yyan115.opentune.data

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp

/**
 * Writes [fault] to the debug log of the app that this context belongs to, for code that holds a
 * context and not the app.
 */
@WritesLog
@OptIn(UnstableApi::class)
fun Context.logFault(fault: Fault, detail: String? = null, cause: Throwable? = null) {
    (applicationContext as? OpenTuneApp)?.debugLog?.fault(fault, detail, cause)
}

/**
 * Opens [intent] in another app or a page of Android. An intent that no app takes is written as
 * [Fault.ACTIVITY_NOT_FOUND] with [what].
 */
fun Context.openOrLog(intent: android.content.Intent, what: String) {
    runCatching { startActivity(intent) }.onFailure { logFault(Fault.ACTIVITY_NOT_FOUND, what, it) }
}

/** Writes a line to the debug log of the app that this context belongs to. */
@WritesLog
@OptIn(UnstableApi::class)
fun Context.logLine(category: DebugLog.Category, text: String, song: DebugLog.Song? = null) {
    (applicationContext as? OpenTuneApp)?.debugLog?.add(category, text, song)
}
