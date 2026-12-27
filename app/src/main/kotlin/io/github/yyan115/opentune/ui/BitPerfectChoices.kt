package io.github.yyan115.opentune.ui

import android.graphics.Typeface
import android.os.Build
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Normalization
import io.github.yyan115.opentune.data.Settings

/**
 * A bit-perfect connection sends the audio of a song to the device as it is, so nothing that
 * changes the audio can be on with it: the equalizer and volume normalization. Turning bit-perfect
 * output on turns them off after a warning, and while it is on they are shown as not available.
 */
enum class ChangesAudio(@StringRes val explanation: Int) {
    EQUALIZER(R.string.bitperfect_off_equalizer),
    NORMALIZATION(R.string.bitperfect_off_normalization)
}

fun Settings.usesBitPerfect() = bitPerfect && Build.VERSION.SDK_INT >= 34

/** The settings that change the audio and are on. */
fun Settings.changingAudio(): Set<ChangesAudio> = buildSet {
    if (equalizer) add(ChangesAudio.EQUALIZER)
    if (normalization != Normalization.OFF) add(ChangesAudio.NORMALIZATION)
}

fun Settings.withBitPerfect() =
    copy(bitPerfect = true, equalizer = false, normalization = Normalization.OFF)

/**
 * Asks before bit-perfect output turns other settings off. It names the ones that are on. It
 * [stays] when the app asks by itself.
 */
@Composable
fun TurnOnBitPerfectDialog(
    settings: Settings,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    stays: Boolean = false
) {
    val on = settings.changingAudio()
    val text = when {
        on.size > 1 -> R.string.bitperfect_on_both
        ChangesAudio.EQUALIZER in on -> R.string.bitperfect_on_equalizer
        else -> R.string.bitperfect_on_normalization
    }
    AppDialog(
        stays = stays,
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.bitperfect_on_title)) },
        text = { Text(namesInBold(text)) },
        confirmButton = {
            DialogConfirm(onClick = onConfirm) { Text(stringResource(R.string.bitperfect_turn_on)) }
        },
        dismissButton = {
            DialogDismiss(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

/** Offers to turn bit-perfect output off, for a listener who wants a setting that it excludes. */
@Composable
fun TurnOffBitPerfectDialog(wanted: ChangesAudio, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AppDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.bitperfect_off_title)) },
        text = { Text(namesInBold(wanted.explanation)) },
        confirmButton = {
            DialogConfirm(onClick = onConfirm) {
                Text(stringResource(R.string.bitperfect_turn_off))
            }
        },
        dismissButton = {
            DialogDismiss(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

/** A string resource whose bold parts, which are the names of features, stay bold. */
@Composable
private fun namesInBold(@StringRes id: Int): AnnotatedString {
    val text = LocalResources.current.getText(id)
    return buildAnnotatedString {
        append(text.toString())
        if (text is Spanned) {
            text.getSpans(0, text.length, StyleSpan::class.java).filter {
                it.style == Typeface.BOLD
            }
                .forEach {
                    addStyle(
                        SpanStyle(fontWeight = FontWeight.SemiBold),
                        text.getSpanStart(it),
                        text.getSpanEnd(it)
                    )
                }
        }
    }
}
