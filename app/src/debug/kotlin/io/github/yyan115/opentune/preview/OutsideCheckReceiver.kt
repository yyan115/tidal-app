package io.github.yyan115.opentune.preview

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Track
import java.io.File
import kotlin.concurrent.thread

/**
 * Used by scripts/outside_app.sh, for checks that cause what no test inside the app can: commands
 * of another app, headphones and the network. "seed" puts the audio files of the folder
 * outside-songs into the library and passes the first screens. "forget" removes the saved queue.
 */
@UnstableApi
class OutsideCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as OpenTuneApp
        val answer = goAsync()
        val _ = thread {
            //noinspection SilentRunCatching: the failure goes back to the check script as the answer of the broadcast
            answer.resultData = runCatching {
                when (intent.getStringExtra("command")) {
                    "seed" -> seed(app)
                    "forget" -> forget(app)
                    else -> "unknown command"
                }
            }.getOrElse { "failed: ${it.javaClass.simpleName}" }
            answer.finish()
        }
    }

    private fun forget(app: OpenTuneApp): String {
        val playback = app.getSharedPreferences("playback", Context.MODE_PRIVATE)
        return if (playback.edit().clear().commit()) "forgotten" else "failed: not stored"
    }

    private fun seed(app: OpenTuneApp): String {
        val files = File(app.filesDir, "outside-songs").listFiles().orEmpty().sortedBy { it.name }
        files.forEachIndexed { index, file ->
            app.library.save(
                Track(
                    "local:outside-${index + 1}",
                    "Outside Song ${index + 1}",
                    "Outside Artist",
                    localUri = Uri.fromFile(file).toString(),
                    durationMs = 600_000
                )
            )
        }
        app.settings.update {
            it.copy(welcomeDone = true, setupPending = false, offline = true, checkUpdates = false)
        }
        return "seeded ${files.size}"
    }
}
