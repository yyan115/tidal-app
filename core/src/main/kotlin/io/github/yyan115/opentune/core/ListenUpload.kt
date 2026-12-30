package io.github.yyan115.opentune.core

import java.io.IOException
import org.json.JSONObject

/** Sends the listens that wait for the scrobbling server, a batch at a time. */
object ListenUpload {
    /**
     * [next] gives up to the asked number of waiting listens as pairs of an id and a payload,
     * [submit] sends them and [sent] removes them from the queue. A listen leaves the queue only
     * when the server took it or refused that listen itself. The listens of a batch that the
     * server refuses go one at a time, so that one bad listen removes no other, and none blocks
     * the listens after it. The upload ends when nothing waits, or when the server cannot take
     * listens at the moment: it cannot be reached, its address is wrong, it does not accept the
     * token, or it limits the rate. The listens then wait for the next upload. Each failure that
     * ends the upload or removes a listen goes to [failed] with the number of listens that it
     * removed. One upload makes [MAX_REQUESTS] requests at most, and what is left goes with the
     * next one.
     *
     * Listens whose answer was lost wait as well, so the server can get them a second time. It
     * keeps them once: ListenBrainz tells listens apart by their time and song, and Maloja by their
     * time.
     */
    fun flush(
        next: (limit: Int) -> List<Pair<Long, String>>,
        submit: (List<JSONObject>) -> Unit,
        sent: (List<Long>) -> Unit,
        failed: (Exception, Int) -> Unit
    ) {
        // How many listens of a refused batch still go one at a time.
        var alone = 0
        repeat(MAX_REQUESTS) {
            val pending = next(if (alone > 0) 1 else BATCH)
            if (pending.isEmpty()) return
            try {
                submit(pending.map { JSONObject(it.second) })
            } catch (error: ServiceException) {
                //noinspection SilentCatch: failed hands the failure to the app, which writes it to its log
                if (!refusesListens(error)) {
                    failed(error, 0)
                    return
                }
                if (pending.size > 1) {
                    alone = pending.size
                    return@repeat
                }
                failed(error, 1)
            } catch (error: IOException) {
                //noinspection SilentCatch: failed hands the failure to the app, which writes it to its log
                failed(error, 0)
                return
            }
            sent(pending.map { it.first })
            if (alone > 0) alone--
        }
    }

    private fun refusesListens(error: ServiceException) =
        error.problem == Problem.SCROBBLE_LISTEN_REJECTED && error.refused

    private const val BATCH = 50

    /** With 50 listens in a batch, these are 25,000 listens. */
    private const val MAX_REQUESTS = 500
}
