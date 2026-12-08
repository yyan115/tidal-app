package io.github.yyan115.opentune.ui

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.data.DebugReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The whole debug log as it would leave the phone, with the two ways to take it off the phone: a file or the share sheet of Android. */
@UnstableApi
@Composable
fun DebugLogPage() {
    val context = LocalContext.current
    val app = context.applicationContext as OpenTuneApp
    val sections by produceState<List<DebugReport.Section>?>(null) { value = withContext(Dispatchers.IO) { DebugReport.sections(app) } }
    DebugLogContent(sections)
}

@UnstableApi
@Composable
fun DebugLogContent(sections: List<DebugReport.Section>?) {
    val report = remember(sections) { sections?.let(DebugReport::text) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val name = remember { "opentune-log-${SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())}.txt" }
    val save = rememberLauncherForActivityResult(CreateDocumentAtRoot("text/plain")) { uri ->
        val text = report ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } } }
    }
    fun share(text: String) = scope.launch {
        val file = withContext(Dispatchers.IO) { File(context.cacheDir, "debug").apply { mkdirs() }.resolve(name).also { it.writeText(text) } }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        runCatching { context.startActivity(Intent.createChooser(send, null)) }
    }
    Column(Modifier.fillMaxSize().testTag("debug-log")) {
        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp).testTag("debug-log-text")) {
                // The page already has its title, so the heading of the file is not repeated here.
                sections?.forEach { section -> LogSection(section) }
            }
        }
        if (report == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TuneOutlinedButton(onClick = { save.launch(name) }, modifier = Modifier.weight(1f).testTag("debug-log-save"), enabled = report != null) { Text(stringResource(R.string.action_save)) }
            TuneButton(onClick = { report?.let(::share) }, modifier = Modifier.weight(1f).testTag("debug-log-share"), enabled = report != null) { Text(stringResource(R.string.debug_log_share)) }
        }
    }
}

/** A section with its name beside its lines, so that a long line wraps under itself. With large text the name stands above the lines. */
@UnstableApi
@Composable
private fun LogSection(section: DebugReport.Section) {
    if (LocalDensity.current.fontScale > 1.3f) Column(Modifier.padding(top = 8.dp)) {
        LogText(section.name)
        section.lines.forEach { LogText(it, Modifier.padding(start = 12.dp)) }
    } else Row(Modifier.padding(top = 4.dp)) {
        LogText(section.name, Modifier.width(104.dp))
        Column(Modifier.weight(1f)) { section.lines.forEach { LogText(it) } }
    }
}

@Composable
private fun LogText(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontFamily = AppFonts.mono, fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
