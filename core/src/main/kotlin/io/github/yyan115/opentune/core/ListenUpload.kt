package io.github.yyan115.opentune.core

import java.io.IOException
import org.json.JSONObject

/** Sends the listens that wait for the scrobbling server, a batch at a time. */
object ListenUpload {
    /**
     * [next] gives the next waiting listens as pairs of an id and a payload, [submit] sends them
     * and [sent] removes them from the queue. A batch that the server refuses for good is removed,
     * so that it cannot block the listens after it. The upload ends when nothing waits, or when the
     * server cannot take listens at the moment: it cannot be reached, it does not accept the token,
     * or it limits the rate. The listens then wait for the next upload. Each failure goes to
     * [failed] with the number of listens that it removed, which is 0 for listens that wait. One
     * upload sends [MAX_BATCHES] batches at most, and what is left goes with the next one.
     *
     * Listens whose answer was lost wait as well, so the server can get them a second time. It
     * keeps them once: ListenBrainz tells listens apart by their time and song, and Maloja by their
     * time.
     */
    fun flush(
        next: () -> List<Pair<Long, String>>,
        submit: (List<JSONObject>) -> Unit,
        sent: (List<Long>) -> Unit,
        failed: (Exception, Int) -> Unit
    ) {
        repeat(MAX_BATCHES) {
            val pending = next()
            if (pending.isEmpty()) return
            try {
                submit(pending.map { JSONObject(it.second) })
            } catch (error: ServiceException) {
                //noinspection SilentCatch: failed hands the failure to the app, which writes it to its log
                if (!error.refused) {
                    failed(error, 0)
                    return
                }
                failed(error, pending.size)
            } catch (error: IOException) {
                //noinspection SilentCatch: failed hands the failure to the app, which writes it to its log
                failed(error, 0)
                return
            }
            sent(pending.map { it.first })
        }
    }

    /** With 50 listens in a batch, these are 25,000 listens. */
    private const val MAX_BATCHES = 500
}
