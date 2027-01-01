package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.problemText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Loads the credits of a song or an album into their sheet. The answer for a sheet that was closed,
 * or that shows another song by then, is dropped. It is used on the main thread.
 */
@UnstableApi
internal class CreditsLoader(
    private val app: OpenTuneApp,
    private val work: AccountWork,
    private val ui: MutableStateFlow<AppState>
) {
    private var load: Job? = null

    fun show(kind: String, id: String, title: String) {
        load?.cancel()
        ui.update { it.copy(credits = CreditsUi(title, kind = kind, id = id)) }
        load = work.launch {
            try {
                val credits = app.tidal.credits(kind, id)
                answer { it.copy(loading = false, credits = credits) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(Fault.DETAIL_LOAD_FAILED, "credits of a $kind", error)
                answer { it.copy(loading = false, error = app.problemText(error)) }
            }
        }
    }

    /** Ends the load, because the sheet closes. */
    fun end() {
        load?.cancel()
    }

    private fun answer(change: (CreditsUi) -> CreditsUi) = ui.update { state ->
        state.copy(credits = state.credits?.let(change))
    }
}
