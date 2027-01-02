package io.github.yyan115.opentune.ui

import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BulkDownload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * A question about a download of a long list, with the name of the list, and why the list ends
 * early when it does.
 */
data class AskedDownload(
    val songs: List<Track>,
    val name: String = "",
    val cutShort: String? = null
)

/**
 * The downloads of lists whose songs are asked for after the tap. The load is work of the account
 * and its question is part of the state of the model, so that a page that is scrolled or left takes
 * neither of them away. It is used on the main thread.
 */
internal class ListDownloads(
    private val work: AccountWork,
    private val ui: MutableStateFlow<AppState>,
    private val say: (String) -> Unit
) {
    private val loading = mutableSetOf<String>()

    /**
     * Gives [download] the songs of [list] that are not on the device, after a question when they
     * are many or when the list ends early. [songs] says with its argument why it does. A second
     * tap while the list is on its way changes nothing.
     */
    fun start(
        list: String,
        name: String,
        aiAllowed: Boolean,
        songs: suspend (cutShort: (String) -> Unit) -> List<Track>,
        download: (List<Track>) -> Unit
    ) {
        if (!loading.add(list)) return
        work.launch {
            try {
                var cutShort: String? = null
                val missing = BulkDownload.pending(songs { cutShort = it }, aiAllowed)
                val why = cutShort
                when {
                    missing.isEmpty() -> why?.let(say)

                    why != null || BulkDownload.needsConfirmation(missing.size) ->
                        ask(AskedDownload(missing, name, why))

                    else -> download(missing)
                }
            } finally {
                loading -= list
            }
        }
    }

    private fun ask(question: AskedDownload) = ui.update {
        val asked = it.questions.downloads + question
        it.copy(questions = it.questions.copy(downloads = asked))
    }

    /** The oldest question was answered or closed. */
    fun answered() = ui.update {
        val left = it.questions.downloads.drop(1)
        it.copy(questions = it.questions.copy(downloads = left))
    }
}
