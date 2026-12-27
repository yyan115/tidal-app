package io.github.yyan115.opentune.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.yyan115.opentune.OutputStop
import io.github.yyan115.opentune.R

/**
 * The notice that the audio output stopped and playback is paused. [onViewLog] opens the debug log,
 * and [onDismiss] takes the notice away before that. The notice is a dialog, so that it shows over
 * the full player and a music video as well.
 */
@Composable
fun OutputStopDialog(stop: OutputStop, onDismiss: () -> Unit, onViewLog: () -> Unit) {
    val line = textOf(stop)
    val text: (@Composable () -> Unit)? = if (line == null) null else ({ Text(line) })
    AppDialog(
        stays = true,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleOf(stop))) },
        text = text,
        confirmButton = {
            DialogConfirm(onClick = {
                onDismiss()
                onViewLog()
            }) { Text(stringResource(R.string.debug_log_view)) }
        },
        dismissButton = {
            DialogDismiss(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        }
    )
}

private fun titleOf(stop: OutputStop): Int = when (stop) {
    is OutputStop.BitPerfect -> R.string.bitperfect_failed_title

    is OutputStop.BitPerfectUnavailable,
    is OutputStop.BitPerfectReduced -> R.string.bitperfect_unavailable_title

    OutputStop.Unresponsive -> R.string.output_not_responding
}

/** The sentence under the title, which names the format of the song, or null without one. */
@Composable
private fun textOf(stop: OutputStop): String? = when (stop) {
    is OutputStop.BitPerfect -> stringResource(R.string.bitperfect_failed_text, stop.label)

    is OutputStop.BitPerfectUnavailable ->
        stringResource(R.string.bitperfect_unavailable_text, stop.label)

    is OutputStop.BitPerfectReduced -> stringResource(R.string.bitperfect_reduced_text, stop.label)

    OutputStop.Unresponsive -> null
}
