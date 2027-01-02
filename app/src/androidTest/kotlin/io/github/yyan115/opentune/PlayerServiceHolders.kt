package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.PlaybackService

/**
 * Who is connected to the service of the player, as Android lists it. A service does not end while
 * another app or a test holds a connection to it, and the failure of a wait for its end names them.
 */
@UnstableApi
internal fun playerServiceHolders(): String {
    val app = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    val parts = listOf("ServiceRecord{", "startRequested=", "AppBindRecord{", "ConnectionRecord{")
    val service = PlaybackService::class.java.name
    return ScreenOverride.shell("dumpsys activity services $app/$service")
        .lineSequence().map(String::trim).filter { line -> parts.any { it in line } }.distinct()
        .joinToString(" | ").ifEmpty { "Android lists no service of the player" }
}
