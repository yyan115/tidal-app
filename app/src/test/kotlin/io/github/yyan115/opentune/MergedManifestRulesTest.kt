package io.github.yyan115.opentune

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * What the libraries add to the manifest of the release app. A library can bring a service, a
 * receiver or a provider that works by itself, and this is where one shows up before it ships. The
 * test reads the merged manifest of the release build (see app/build.gradle.kts). A new component,
 * permission or initializer fails it until it is entered here after a look at what it does. None of
 * the present ones opens a connection from the process of the app, and none is analytics,
 * advertising, crash reporting or push. WorkManager only schedules the jobs of the app. The font
 * provider that Emoji2 asks for the emoji font is a system app, which makes any font download.
 */
class MergedManifestRulesTest {
    private val android = "http://schemas.android.com/apk/res/android"
    private val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File(System.getProperty("releaseManifest")!!)).documentElement
    private val own = "io.github.yyan115.opentune."

    private fun names(tag: String, within: Element = manifest): Set<String> {
        val nodes = within.getElementsByTagName(tag)
        return (0 until nodes.length).map {
            (nodes.item(it) as Element).getAttributeNS(android, "name")
        }.toSet()
    }

    @Test fun thePermissionsAreTheOnesTheAppAndWorkManagerNeed() {
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.WAKE_LOCK",
                "android.permission.MODIFY_AUDIO_SETTINGS",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.POST_NOTIFICATIONS",
                // WorkManager, to continue the jobs of the app after a restart of the phone.
                "android.permission.RECEIVE_BOOT_COMPLETED",
                // AndroidX Core, for a receiver that the app registers and does not export.
                own + "DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
            ),
            names("uses-permission")
        )
    }

    @Test fun theComponentsAreTheOnesOfTheAppAndOfItsLibraries() {
        assertEquals(
            setOf(
                own + "MainActivity",
                // Nothing to see, for Android 16 alone, see ClearTask.kt.
                own + "ui.ClearTaskActivity",
                "androidx.media3.session.BluetoothValidationActivity"
            ),
            names("activity")
        )
        assertEquals(
            setOf(
                own + "playback.PlaybackService",
                "androidx.work.impl.foreground.SystemForegroundService",
                "androidx.work.impl.background.systemjob.SystemJobService",
                "androidx.room.MultiInstanceInvalidationService"
            ),
            names("service")
        )
        assertEquals(
            setOf(
                "androidx.media3.session.MediaButtonReceiver",
                own + "data.DownloadCancelReceiver",
                own + "playback.NowPlayingWidget",
                "androidx.work.impl.utils.ForceStopRunnable\$BroadcastReceiver",
                "androidx.work.impl.background.systemalarm.RescheduleReceiver",
                "androidx.work.impl.diagnostics.DiagnosticsReceiver",
                "androidx.profileinstaller.ProfileInstallReceiver"
            ),
            names("receiver")
        )
        assertEquals(
            setOf("androidx.core.content.FileProvider", "androidx.startup.InitializationProvider"),
            names("provider")
        )
    }

    @Test fun theLibrariesStartTheseInitializersWhenTheAppStarts() {
        val providers = manifest.getElementsByTagName("provider")
        val startup = (0 until providers.length).map { providers.item(it) as Element }.single {
            it.getAttributeNS(android, "name") == "androidx.startup.InitializationProvider"
        }
        assertEquals(
            setOf(
                "androidx.work.WorkManagerInitializer",
                "androidx.emoji2.text.EmojiCompatInitializer",
                "androidx.lifecycle.ProcessLifecycleInitializer",
                "androidx.profileinstaller.ProfileInstallerInitializer",
                "okhttp3.internal.platform.PlatformInitializer"
            ),
            names("meta-data", startup)
        )
    }

    @Test fun thePlainHttpStaysOffInTheReleaseApp() {
        val application = manifest.getElementsByTagName("application").item(0) as Element
        assertEquals("false", application.getAttributeNS(android, "usesCleartextTraffic"))
        assertEquals("", application.getAttributeNS(android, "networkSecurityConfig"))
    }
}
