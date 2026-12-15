package io.github.yyan115.opentune.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.data.DownloadFolder

/**
 * The page that follows the first sign-in. It lists the folder for downloads, which is required, and the optional permissions that this
 * version of Android has. Each one can be left as it is.
 */
@Composable
fun SetupScreen(folder: String, onFolderPicked: (Uri) -> Unit, onContinue: () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(onFolderPicked) }
    Surface(Modifier.fillMaxSize().testTag("setup"), color = MaterialTheme.colorScheme.background) {
        // A wide screen, such as a tablet, keeps the page in a column of the width of a phone, so that its button does not span the screen.
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 24.dp)) {
            Spacer(Modifier.height(48.dp))
            Text(stringResource(R.string.setup_title), Modifier.padding(horizontal = 24.dp), style = AppFonts.title(44, 50))
            Text(stringResource(R.string.setup_intro), Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionTitle(stringResource(R.string.setup_required))
            PermissionRow(OpenTuneIcons.Folder, stringResource(R.string.settings_download_folder),
                stringResource(R.string.setup_folder_text, DownloadFolder.summary(folder, stringResource(R.string.volume_internal), stringResource(R.string.volume_card), stringResource(R.string.setup_folder_chosen)))) {
                TextButton(onClick = { picker.launch(StorageRoot.uri) }, modifier = Modifier.testTag("setup-folder")) { Text(stringResource(R.string.setup_change)) }
            }
            if (hasOptionalPermissions()) {
                SectionTitle(stringResource(R.string.setup_optional))
                OptionalPermissions()
            }
            Spacer(Modifier.weight(1f))
            TuneButton(onClick = onContinue, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = 52.dp).testTag("setup-continue")) { Text(stringResource(R.string.setup_continue)) }
        }
        }
    }
}
