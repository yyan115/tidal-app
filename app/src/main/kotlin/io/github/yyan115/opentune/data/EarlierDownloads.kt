package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.yyan115.opentune.OpenTuneApp

/**
 * The queue of version 0.8.4 and earlier, which kept every download as a job of its own. The jobs carry the song and their place in the queue as
 * tags. They move into the [DownloadList] once, after an update, in their order.
 */
@UnstableApi
class EarlierDownloads(private val app: OpenTuneApp) {
    fun moveTo(list: DownloadList) {
        val manager = WorkManager.getInstance(app)
        val jobs = manager.getWorkInfosByTag(TAG).get().filter {
            !it.state.isFinished ||
                it.state == WorkInfo.State.FAILED
        }
        if (jobs.isEmpty()) return
        val songs = jobs.sortedBy { orderOf(it.tags) ?: Long.MAX_VALUE }.map { job ->
            job to
                trackIdOf(job.tags)?.let(app.library::get)
        }
        val count = list.add(
            songs.mapNotNull { (job, track) ->
                track?.let {
                    val failed =
                        job.state == WorkInfo.State.FAILED
                    Download(it, failed, if (failed) job.outputData.getString("error") else null)
                }
            }
        )
        // A job whose song is not in the library still holds it. It moves the song by itself when Android runs it.
        val (known, unknown) = songs.partition { it.second != null }
        if (unknown.none { !it.first.state.isFinished }) {
            manager.cancelAllWorkByTag(TAG).result.get()
        } else {
            known.forEach { manager.cancelWorkById(it.first.id).result.get() }
        }
        manager.pruneWork()
        app.debugLog.add(
            DebugLog.Category.DL,
            "$count downloads taken over from the queue of an earlier version"
        )
    }

    companion object {
        const val TAG = "audio-download"
        const val TRACK = "track"
        private const val TRACK_TAG = "track:"
        private const val ORDER_TAG = "order:"

        fun orderOf(tags: Set<String>): Long? = tags.firstOrNull {
            it.startsWith(ORDER_TAG)
        }?.removePrefix(ORDER_TAG)?.toLongOrNull()
        fun trackIdOf(tags: Set<String>): String? =
            tags.firstOrNull { it.startsWith(TRACK_TAG) }?.removePrefix(TRACK_TAG)
    }
}
