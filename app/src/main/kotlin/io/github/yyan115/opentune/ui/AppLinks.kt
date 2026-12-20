package io.github.yyan115.opentune.ui

import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import io.github.yyan115.opentune.core.TidalLink
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.logLine

/**
 * Whether Android opens links of TIDAL in this app. The domain is TIDAL's, so Android never gives its links to another app by itself: the listener
 * adds them under "Open by default". Android 12 and later have that page. Earlier versions ask which app to use when a link is opened.
 */
object AppLinks {
    const val TIDAL_APP = "com.aspiro.tidal"

    fun applies() = Build.VERSION.SDK_INT >= 31

    /** Whether the listener gave this app every address of TIDAL that it can open. */
    fun allowed(context: Context): Boolean = if (Build.VERSION.SDK_INT >=
        31
    ) {
        holds(context, context.packageName, all = true)
    } else {
        true
    }

    /** Whether TIDAL's own app has the links, which Android does not let another app take over. */
    fun heldByTidal(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 31 && holds(context, TIDAL_APP, all = false)

    @RequiresApi(31)
    private fun holds(context: Context, packageName: String, all: Boolean): Boolean = runCatching {
        val state =
            context.getSystemService(
                DomainVerificationManager::class.java
            ).getDomainVerificationUserState(packageName)
                ?: return false
        val held = state.hostToStateMap.filterValues {
            it ==
                DomainVerificationUserState.DOMAIN_STATE_SELECTED ||
                it == DomainVerificationUserState.DOMAIN_STATE_VERIFIED
        }.keys
        state.isLinkHandlingAllowed &&
            if (all) held.containsAll(TidalLink.HOSTS) else TidalLink.HOSTS.any(held::contains)
    }.onFailure {
        context.logLine(
            DebugLog.Category.APP,
            "link settings of $packageName unreadable: ${DebugLog.describe(it)}"
        )
    }.getOrDefault(false)

    /** The page of Android where the links of [packageName] are added and turned off. */
    @RequiresApi(31)
    fun settings(packageName: String): Intent =
        Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:$packageName"))
}
