package io.github.yyan115.opentune.ui

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.data.logFault
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the debug log page shows, which the actions beside its title take off the phone. Song names
 * are left out until the listener includes them.
 */
@UnstableApi
@Stable
class DebugLogState {
    var names by mutableStateOf(false)
    internal var header by mutableStateOf(emptyList<String>())
    internal var entries by mutableStateOf<List<DebugLog.Entry>?>(null)

    val lines: List<String>? by derivedStateOf {
        entries?.let { DebugReport.lines(header, it, names) }
    }
}

/** The debug log as it would leave the phone. It opens at its newest lines. */
@UnstableApi
@Composable
fun DebugLogPage(state: DebugLogState) {
    val app = LocalContext.current.applicationContext as OpenTuneApp
    LaunchedEffect(state) {
        val (header, entries) = withContext(Dispatchers.IO) {
            DebugReport.header(app) to
                app.debugLog.entries()
        }
        state.header = header
        state.entries = entries
    }
    DebugLogContent(state)
}

@UnstableApi
@Composable
fun DebugLogContent(state: DebugLogState) {
    val lines = state.lines
    val list = lines?.let {
        rememberLazyListState(initialFirstVisibleItemIndex = (it.size - 1).coerceAtLeast(0))
    }
    // A name makes its line taller, and the list keeps the line at its top in place. A listener
    // who is at the newest line stays there.
    var stayAtEnd by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().testTag("debug-log")) {
        SwitchRow(OpenTuneIcons.MusicNote, stringResource(R.string.debug_log_names), state.names, {
            stayAtEnd = list?.canScrollForward == false
            state.names = it
        })
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (lines == null || list == null) {
            LoadingArea(Modifier.weight(1f))
        } else {
            // The list goes to its end only when it holds the new lines. A layout can come between
            // the switch and those lines, and it would spend the request on the old ones.
            if (stayAtEnd) {
                SideEffect {
                    list.requestScrollToItem(lines.lastIndex)
                    stayAtEnd = false
                }
            }
            // A line that wraps is indented, so that the next time is easy to find.
            val style = TextStyle(
                fontFamily = AppFonts.mono,
                fontSize = 11.sp,
                lineHeight = 17.sp,
                textIndent = TextIndent(restLine = 20.sp)
            ).readByWords(LocalLayoutDirection.current)
            SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    Modifier.fillMaxSize().testTag("debug-log-text"),
                    state = list,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp)
                ) {
                    items(lines.size) {
                        val line = lines[it]
                        Text(
                            line.ifEmpty { " " },
                            // A screen reader stops at every text, and this one has nothing to say.
                            if (line.isEmpty()) Modifier.clearAndSetSemantics { } else Modifier,
                            style = style,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/**
 * Writes the debug log [text] into the file at [uri] that the listener picked, and says whether it
 * did. A file that cannot be written is written down in the log.
 */
@IgnorableReturnValue
fun saveLog(context: android.content.Context, uri: android.net.Uri, text: String): Boolean =
    runCatching {
        (
            context.contentResolver.openOutputStream(uri, "wt")
                ?: throw java.io.IOException("No stream for the file")
            ).use { it.write(text.toByteArray()) }
    }
        .onFailure {
            context.logFault(
                io.github.yyan115.opentune.data.Fault.LOG_EXPORT_FAILED,
                "file not saved",
                it
            )
        }.isSuccess

/**
 * Saves the debug log as a file or hands it to the share sheet of Android. [notify] shows the
 * message when that fails.
 */
@UnstableApi
@Composable
fun DebugLogActions(state: DebugLogState, notify: (String) -> Unit = {}) {
    val context = LocalContext.current
    val failed = stringResource(R.string.page_error_generic)
    val scope = rememberCoroutineScope()
    val name = remember {
        "opentune-log-${SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())}.txt"
    }
    val ready = state.entries != null
    val save = rememberLauncherForActivityResult(CreateDocumentAtRoot("text/plain")) { uri ->
        if (uri != null) {
            scope.launch {
                // Android can build the screen again while the file picker is open. The log is
                // read again then, and the file waits for it.
                val lines = snapshotFlow { state.lines }.filterNotNull().first()
                val saved = withContext(Dispatchers.IO) {
                    saveLog(context, uri, DebugReport.text(lines))
                }
                if (!saved) notify(failed)
            }
        }
    }

    @IgnorableReturnValue
    fun share(text: String) = scope.launch {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                File(context.cacheDir, "debug").apply {
                    mkdirs()
                }.resolve(name).also { it.writeText(text) }
            }
                .onFailure {
                    context.logFault(
                        io.github.yyan115.opentune.data.Fault.LOG_EXPORT_FAILED,
                        "file for sharing not written",
                        it
                    )
                }.getOrNull()
        }
        if (file == null) {
            notify(failed)
            return@launch
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).setType(
            "text/plain"
        ).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        runCatching { context.startActivity(Intent.createChooser(send, null)) }
            .onFailure {
                context.logFault(
                    io.github.yyan115.opentune.data.Fault.LOG_EXPORT_FAILED,
                    "share sheet not opened",
                    it
                )
                notify(failed)
            }
    }
    IconButton(onClick = {
        save.launch(name)
    }, modifier = Modifier.testTag("debug-log-save"), enabled = ready) {
        Icon(OpenTuneIcons.Download, stringResource(R.string.action_save), Modifier.size(22.dp))
    }
    IconButton(onClick = {
        state.lines?.let { share(DebugReport.text(it)) }
    }, modifier = Modifier.testTag("debug-log-share"), enabled = ready) {
        Icon(OpenTuneIcons.Share, stringResource(R.string.debug_log_share), Modifier.size(22.dp))
    }
}
