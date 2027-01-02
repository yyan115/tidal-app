package io.github.yyan115.opentune.core

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The table of faults for the scrobbling server: a row for each request of the ListenBrainz
 * client, and a row for the upload of the listens that wait, which must lose none of them to a
 * fault.
 */
object ListenSteps {
    private const val OK = """{"status":"ok"}"""
    private const val QUEUED = 3
    private val listen = Listen(1_700_000_000, "Artist", "Title", "Album", 200_000, 3)

    private fun client(wire: Wire) =
        ListenBrainzClient(wire.http, { wire.server.url("/") }, { "token" }, "1.0")

    /**
     * What a submission of listens must do. An outage and a page in place of the confirmation are
     * an IOException, so that the listens wait, and a rate limit passes by. The status 200 is the
     * acknowledgement of the server, so a body that is cut after it is a submission that was taken.
     */
    private fun submission(fault: NetworkFault): Expect = when (fault) {
        NetworkFault.SERVER_ERROR -> Expect.Connection
        NetworkFault.RATE_LIMIT -> Expect.Refusal(Problem.SCROBBLE_LISTEN_REJECTED, 429)
        NetworkFault.CUT_IN_BODY -> Expect.Unchanged
        NetworkFault.NOT_JSON -> Expect.Connection
        else -> NetworkFaults.jsonApi(fault)
    }

    private fun tokenCheck(fault: NetworkFault): Expect = when (fault) {
        NetworkFault.SERVER_ERROR -> Expect.Refusal(Problem.SCROBBLE_CHECK_FAILED, 500)
        NetworkFault.RATE_LIMIT -> Expect.Refusal(Problem.SCROBBLE_CHECK_FAILED, 429)
        NetworkFault.NOT_JSON -> Expect.Refusal(Problem.SCROBBLE_CHECK_FAILED, 200)
        else -> NetworkFaults.jsonApi(fault)
    }

    val all = listOf(
        FaultRow(
            "one listen",
            "POST /1/submit-listens",
            NetworkFaults.reply(OK),
            base = ::submission
        ) {
            val client = client(it)
            Done(NetworkFaults.attempt { client.submit(listOf(client.listenJson(listen))) })
        },
        FaultRow(
            "several listens",
            "POST /1/submit-listens",
            NetworkFaults.reply(OK),
            base = ::submission
        ) {
            val client = client(it)
            val listens = listOf(listen, listen.copy(listenedAt = 1_700_000_100))
            Done(NetworkFaults.attempt { client.submit(listens.map(client::listenJson)) })
        },
        FaultRow(
            "playing now",
            "POST /1/submit-listens",
            NetworkFaults.reply(OK),
            base = ::submission
        ) {
            Done(NetworkFaults.attempt { client(it).playingNow("Artist", "Title", "Album", 1_000) })
        },
        FaultRow(
            "check of the token",
            "GET /1/validate-token",
            NetworkFaults.reply("""{"valid":true,"user_name":"someone"}"""),
            base = ::tokenCheck
        ) { Done(NetworkFaults.attempt { client(it).validate() }) }
    )

    /** Three listens wait and are uploaded. Only a server that took them lets them leave. */
    val uploads = listOf(
        FaultRow(
            "upload of the listens that wait",
            "POST /1/submit-listens",
            NetworkFaults.reply(OK),
            base = { Expect.Anything }
        ) { wire ->
            val client = client(wire)
            val queue = CopyOnWriteArrayList(
                (1L..QUEUED).map { it to client.listenJson(listen).toString() }
            )
            val failures = CopyOnWriteArrayList<Int>()
            ListenUpload.flush(
                { limit -> queue.take(limit) },
                client::submit,
                { sent -> queue.removeAll { it.first in sent } }
            ) { _, dropped -> failures += dropped }
            Done(
                Outcome.Returned("${queue.size} wait"),
                whatWaits(wire.fault, queue.size, failures)
            )
        }
    )

    private fun whatWaits(fault: NetworkFault?, waiting: Int, failures: List<Int>) = when {
        fault == null || fault == NetworkFault.SLOW_BODY || fault == NetworkFault.CUT_IN_BODY ->
            "$waiting listens wait after the server took them".takeIf { waiting != 0 }

        waiting != QUEUED -> "$waiting of $QUEUED listens wait, the others left the queue"

        failures != listOf(
            0
        ) -> "the failure was reported with the number of listens dropped: $failures"

        else -> null
    }
}
