package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp

/**
 * The note that a sign-out began, until it has come to its end. It lies in the library and in the
 * preferences, because a phone whose storage is full can refuse one of the two. Each sign-in has a
 * number of its own, and a note names the one that was current when it was written. After another
 * sign-in the note does not count any more, so that it never ends the session of a listener who
 * signed in after the sign-out.
 */
@UnstableApi
internal class SignOutNote(private val app: OpenTuneApp) {
    /** A sign-out of [account] that began after the sign-in with the number [signIn]. */
    private data class Note(val account: String, val signIn: Long)

    /** Notes that the sign-out of [account] began. It throws when neither place takes the note. */
    fun write(account: String) {
        val text = "$account\n${app.sessions.signInNumber()}"
        var refused: Exception? = null
        try {
            app.library.leave(text)
        } catch (error: Exception) {
            app.debugLog.fault(Fault.LIBRARY_WRITE_FAILED, "note of the sign-out", error)
            refused = error
        }
        if (!app.sessions.noteSignOut(text) && refused != null) throw refused
    }

    /**
     * The accounts of the sign-outs that no sign-in has come after. Without the number of a
     * sign-in, as after the preferences were lost, nothing says that one came after, so every note
     * counts. Notes of which none counts are removed.
     */
    fun open(): List<String> {
        val notes = notes()
        val current = app.sessions.signInNumber()
        val open = notes.filter { current == 0L || it.signIn == current }.map { it.account }
        if (open.isEmpty() && notes.isNotEmpty()) remove()
        return open.distinct()
    }

    /**
     * Says that a sign-in comes after every note, also after one that cannot be read now. It throws
     * when this cannot be written, so that no sign-in begins that a note could end.
     */
    fun overtake() = check(app.sessions.numberSignIn()) { "The sign-in has no number." }

    /** Removes the note from both places. It throws when it stays in one of them. */
    fun remove() {
        check(app.sessions.noteSignOut(null)) { "The note of the sign-out is not removed." }
        app.library.left()
    }

    private fun notes(): List<Note> =
        listOfNotNull(app.library.leaving(), app.sessions.signOutNote())
            .map { Note(it.substringBefore('\n'), it.substringAfter('\n').toLongOrNull() ?: 0) }
            .distinct()
}
