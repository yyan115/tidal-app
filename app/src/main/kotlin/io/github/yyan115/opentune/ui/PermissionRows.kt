package io.github.yyan115.opentune.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.chain
import io.github.yyan115.opentune.data.openOrLog

/** Whether this version of Android has a permission that the listener can allow here. */
fun hasOptionalPermissions() = Permissions.notificationsApply() || AppLinks.applies()

/**
 * The permissions that the listener may allow: notifications from Android 13 and the links of TIDAL
 * from Android 12. An app cannot turn a permission off by itself, so the button of an allowed one
 * opens the page of Android where the listener does.
 *
 * [openPage] opens a page of Android and [tidalHolds] tells whether TIDAL's app has the links. The
 * tests replace both.
 */
@Composable
fun OptionalPermissions(
    openPage: ((Intent) -> Unit)? = null,
    tidalHolds: (Context) -> Boolean = AppLinks::heldByTidal
) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var linksHeld by rememberSaveable { mutableStateOf(false) }
    var sentToTidal by rememberSaveable { mutableStateOf(false) }
    // Whether Android could still show its question when Allow was tapped.
    var couldAsk by rememberSaveable { mutableStateOf(false) }
    fun open(intent: Intent) {
        if (openPage != null) {
            openPage(intent)
        } else {
            context.openOrLog(intent, "Android page ${intent.action}")
        }
    }
    // The listener changes these on pages of Android, so they are read again on the way back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refresh++
        // Back from the page of TIDAL. Android lets this app have the links only after TIDAL gave
        // them up, and then its own page follows.
        if (sentToTidal && Build.VERSION.SDK_INT >= 31) {
            sentToTidal = false
            if (!tidalHolds(context) && !AppLinks.allowed(context)) {
                open(AppLinks.settings(context.packageName))
            }
        }
    }
    val notificationSettings = {
        open(
            Intent(
                Settings.ACTION_APP_NOTIFICATION_SETTINGS
            ).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        )
    }
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            refresh++
            // After two refusals Android shows no question any more, and only its own page allows
            // the permission. The second refusal itself was an answer to a question.
            if (!granted && !couldAsk && Build.VERSION.SDK_INT >= 33 && !canAsk(context)) {
                notificationSettings()
            }
        }
    if (Permissions.notificationsApply()) {
        val allowed = remember(refresh) {
            Permissions.granted(context, Manifest.permission.POST_NOTIFICATIONS)
        }
        PermissionRow(
            OpenTuneIcons.Notifications,
            stringResource(R.string.setup_notifications),
            stringResource(R.string.setup_notifications_text)
        ) {
            PermissionButton(allowed, "setup-allow") {
                if (allowed) {
                    notificationSettings()
                } else {
                    couldAsk = canAsk(context)
                    request.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }
    if (AppLinks.applies()) {
        val allowed = remember(refresh) { AppLinks.allowed(context) }
        PermissionRow(
            OpenTuneIcons.Link,
            stringResource(R.string.setup_app_links),
            stringResource(R.string.setup_app_links_text)
        ) {
            PermissionButton(allowed, "setup-links") {
                if (Build.VERSION.SDK_INT >= 31) {
                    if (!allowed && tidalHolds(context)) {
                        linksHeld = true
                    } else {
                        open(AppLinks.settings(context.packageName))
                    }
                }
            }
        }
    }
    if (linksHeld && Build.VERSION.SDK_INT >= 31) {
        AppDialog(
            onDismissRequest = { linksHeld = false },
            title = { Text(stringResource(R.string.links_owned_title)) },
            // Android 16 replaced the switch of that page with a choice of two.
            text = {
                Text(
                    stringResource(
                        if (Build.VERSION.SDK_INT >= 36) {
                            R.string.links_owned_text_choice
                        } else {
                            R.string.links_owned_text_switch
                        }
                    )
                )
            },
            confirmButton = {
                DialogConfirm(onClick = {
                    linksHeld = false
                    sentToTidal = true
                    open(AppLinks.settings(AppLinks.TIDAL_APP))
                }) { Text(stringResource(R.string.links_owned_open)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    linksHeld = false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

private fun Context.activity(): Activity? =
    chain(this) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()

/** Whether Android says that the question about notifications can be explained before it shows. */
private fun canAsk(context: Context): Boolean =
    context.activity()?.shouldShowRequestPermissionRationale(
        Manifest.permission.POST_NOTIFICATIONS
    ) == true

@Composable
private fun PermissionButton(allowed: Boolean, tag: String, onClick: () -> Unit) {
    TextButton(
        onClick,
        Modifier.widthIn(min = 1.dp).testTag(tag),
        contentPadding = FromTheStart
    ) {
        if (allowed) {
            Icon(OpenTuneIcons.Check, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(stringResource(if (allowed) R.string.setup_allowed else R.string.setup_allow))
    }
}

/**
 * A row of a permission. The action sits at the end of the row, and under the text when the text is
 * large, so that the title keeps its width.
 */
@Composable
fun PermissionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    text: String,
    action: @Composable () -> Unit
) {
    if (LocalDensity.current.fontScale > 1.3f) {
        Column {
            SettingRow(icon, title, text)
            Row(Modifier.padding(start = 64.dp, end = 24.dp)) { action() }
        }
    } else {
        SettingRow(icon, title, text, trailing = action)
    }
}

/** The page of the permissions that opens from Settings. */
@Composable
fun PermissionsPage() {
    Column(
        Modifier.fillMaxSize().testTag(
            "permissions-page"
        ).verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.Top,
        horizontalAlignment = Alignment.Start
    ) { OptionalPermissions() }
}
