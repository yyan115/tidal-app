package io.github.yyan115.opentune.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The typed token of the dialog, in memory only, for as long as the screen of the app lasts. */
class TypedToken : ViewModel() {
    private var text: String? = null
    private var number = 0

    /** The number for a dialog that is opened anew. */
    fun next() = number + 1

    /** What the field of the dialog with the number [dialog] held, or null for a new dialog. */
    fun textOf(dialog: Int) = text.takeIf { number == dialog }

    fun keep(dialog: Int, typed: String) {
        number = dialog
        text = typed
    }

    fun forget() {
        text = null
    }
}

@UnstableApi
@Composable
fun ScrobbleDialog(settings: Settings, vm: MainViewModel, onClose: () -> Unit) {
    var enabled by rememberSaveable { mutableStateOf(settings.scrobble) }
    var server by rememberSaveable { mutableStateOf(settings.scrobbleServer) }
    // rememberTextFieldState would write the token into the saved state of the screen. What is
    // typed stays in memory while the screen is built again, so that it stays with its server.
    // After the end of the app the stored token is shown only beside its own server.
    val typed = viewModel<TypedToken>()
    // A dialog that is built again keeps its number, and one that is opened anew gets the next.
    val dialog = rememberSaveable { typed.next() }
    val tokenField = remember {
        TextFieldState(
            typed.textOf(dialog)
                ?: if (server == settings.scrobbleServer) vm.scrobbleToken() else ""
        )
    }
    val token = tokenField.text.toString()
    SideEffect { typed.keep(dialog, token) }
    val close = {
        typed.forget()
        onClose()
    }
    var result by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // The result belongs to the token that was checked.
    LaunchedEffect(token) { result = null }
    AppDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.scrobble_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(R.string.scrobble_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(enabled, role = Role.Switch, onValueChange = { enabled = it }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.scrobble_send),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(enabled, null)
                }
                OutlinedTextField(
                    server,
                    typing {
                        server = it
                        result = null
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.scrobble_server)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
                OutlinedSecureTextField(
                    tokenField,
                    // The field shows dots and tells a screen reader the text behind them.
                    Modifier.fillMaxWidth()
                        .semantics {
                            editableText = AnnotatedString("•".repeat(tokenField.text.length))
                        },
                    label = { Text(stringResource(R.string.scrobble_token)) },
                    inputTransformation = typingInput(),
                    // The default shows the last letter for a moment on most phones.
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    // The keyboard neither learns nor suggests the text of a password.
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password
                    ),
                    supportingText = { Text(stringResource(R.string.scrobble_token_hint)) }
                )
                TextButton(
                    onClick = {
                        checking = true
                        scope.launch {
                            result = vm.checkScrobbling(server, token)
                            checking = false
                        }
                    },
                    enabled = !checking && token.isNotBlank()
                ) {
                    if (checking) {
                        Spinner(Modifier.size(16.dp), strokeWidth = 1.5.dp)
                    } else {
                        Text(stringResource(R.string.scrobble_check))
                    }
                }
                result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            DialogConfirm(onClick = {
                fun keep() = vm.saveScrobbling(enabled && token.isNotBlank(), server, token)
                fun answer(kept: String?) {
                    if (kept == null) close() else result = kept
                }
                // The listens of a login that waits leave the library first, and another change
                // can hold the library for long.
                if (vm.app.sessions.loginHeld) {
                    scope.launch { answer(withContext(Dispatchers.IO) { keep() }) }
                } else {
                    answer(keep())
                }
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            DialogDismiss(onClick = close) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

data class ListeningStats(
    val plays: Int,
    val hours: Long,
    val minutes: Long,
    val tracks: List<io.github.yyan115.opentune.data.LibraryStore.PlayCount>,
    val artists: List<Pair<String, Int>>
)
