package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * A session that ran out is renewed at the token address of TIDAL. Only an answer that says that
 * the grant is gone tells the listener to sign in again: `invalid_grant` of RFC 6749 section 5.2,
 * and the two further answers with which TIDAL's own SDK ends a session. Every other answer leaves
 * the session as it is and is told as what it is: a server that is down or busy, an app that TIDAL
 * refuses, an answer that cannot be read, or an error that TIDAL did not explain.
 */
class TokenRenewalOutageTest {
    private val ran = Session("old", "refresh-old", System.currentTimeMillis() - 1_000, "123", "IN")
    private val valid =
        Session("new", "refresh-new", System.currentTimeMillis() + 3_600_000, "123", "IN")
    private val page = "<html><body>Log in to use this network.</body></html>"

    /** One answer of the token address, and the problem and status that the listener is told. */
    private class Answer(
        val status: Int,
        val body: String,
        val problem: Problem,
        val told: Int,
        val type: String = "application/json"
    ) {
        fun response() = MockResponse().setResponseCode(status).setHeader("Content-Type", type)
            .setBody(body)

        override fun toString() = "$status $body"
    }

    private fun server(status: Int, body: String, problem: Problem) =
        Answer(status, body, problem, status)

    private fun unreadable(status: Int, body: String, type: String = "application/json") =
        Answer(status, body, Problem.UNREADABLE_RESPONSE, 502, type)

    // The status of the problem is 502 and not the status of the answer, because a status of 400
    // to 499 would count as a refusal of the request that needed the renewal.
    private fun unexplained(status: Int, body: String) =
        Answer(status, body, Problem.UNREADABLE_RESPONSE, 502)

    private fun gone(status: Int, body: String) = Answer(status, body, Problem.SESSION_EXPIRED, 401)

    private fun refused(status: Int, body: String) =
        Answer(status, body, Problem.SIGN_IN_CONFIG_REJECTED, 401)

    private val down = listOf(
        server(500, """{"status":500,"userMessage":"Something went wrong"}""", Problem.HTTP_SERVER),
        server(502, page, Problem.HTTP_SERVER),
        server(503, "", Problem.HTTP_SERVER),
        server(504, page, Problem.HTTP_SERVER),
        server(599, page, Problem.HTTP_SERVER),
        // A server that has a problem cannot say that a grant is gone.
        server(500, """{"error":"invalid_grant"}""", Problem.HTTP_SERVER),
        server(
            429,
            """{"status":429,"userMessage":"Too many requests"}""",
            Problem.HTTP_RATE_LIMIT
        ),
        server(429, page, Problem.HTTP_RATE_LIMIT)
    )

    private val unreadableAnswers = listOf(
        unreadable(200, page, "text/html"),
        unreadable(200, ""),
        unreadable(200, "[]"),
        unreadable(200, "not json at all", "text/plain"),
        unreadable(403, page, "text/html"),
        unreadable(401, ""),
        unreadable(400, "Bad Request", "text/plain")
    )

    // TIDAL's own SDK ends a session for 400 invalid_request and 401 access_denied. With another
    // status the two errors say nothing about the session.
    private val notExplained = listOf(
        unexplained(401, """{"error":"invalid_request"}"""),
        unexplained(400, """{"error":"access_denied"}"""),
        unexplained(403, """{"error":"access_denied"}"""),
        unexplained(400, """{"error":"unsupported_grant_type"}"""),
        unexplained(400, """{"error":"invalid_scope"}"""),
        unexplained(400, """{"error":"expired_token"}"""),
        unexplained(400, """{"error":"temporarily_unavailable"}"""),
        unexplained(400, """{"status":400,"subStatus":1002}"""),
        unexplained(499, """{"error":"invalid_request"}"""),
        unexplained(403, """{"error":"a name that is no code"}"""),
        unexplained(400, """{"error":42}""")
    )

    private val refusals = listOf(
        refused(401, """{"error":"invalid_client"}"""),
        refused(400, """{"error":"unauthorized_client"}""")
    )

    private val grantGone = listOf(
        gone(400, """{"error":"invalid_grant"}"""),
        gone(401, """{"error":"invalid_grant","error_description":"Token was revoked"}"""),
        gone(400, """{"error":"invalid_request"}"""),
        gone(401, """{"error":"access_denied"}""")
    )

    /** What the call ends with, the session that it leaves, and the requests that it sent. */
    private class Ended(val error: Throwable?, val session: Session?, val requests: Int)

    private fun renew(
        answer: Answer,
        session: Session,
        api: (RecordedRequest) -> MockResponse
    ): Ended {
        val store = MemorySession(session)
        promptServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    if (request.method == "POST" && request.path == "/oauth/token") {
                        answer.response()
                    } else {
                        api(request)
                    }
            }
            server.start()
            val client = TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                store,
                apiBase = server.url("/v1/").toString(),
                authBase = server.url("/oauth/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
            val error = try {
                runBlocking { client.track("42") }
                null
            } catch (error: Exception) {
                error
            }
            return Ended(error, store.value, server.requestCount)
        }
    }

    private fun complaints(answers: List<Answer>) = answers.mapNotNull { answer ->
        val ended = renew(answer, ran) { MockResponse().setResponseCode(404) }
        val told = ended.error as? ServiceException
        when {
            told == null -> "$answer: the call ended with ${ended.error}"

            told.problem != answer.problem || told.status != answer.told ->
                "$answer: the listener is told ${told.problem} ${told.status}, wanted " +
                    "${answer.problem} ${answer.told}"

            ended.session != ran -> "$answer: the session was changed"

            ended.requests != 1 -> "$answer: ${ended.requests} requests, wanted one"

            told.refused -> "$answer: the failure counts as a refusal of the request"

            told.needsSignIn != (told.status == 401) ->
                "$answer: a sign-in is asked for: ${told.needsSignIn}"

            else -> null
        }
    }

    // Fixes: Message to sign in again and failed downloads during a short outage of TIDAL
    // Fixes the kind (table): Message to sign in again and failed downloads during a short outage of TIDAL
    @Test fun anAnswerThatDoesNotSayTheGrantIsGoneKeepsTheSessionAndIsToldAsWhatItIs() {
        assertEquals(
            emptyList<String>(),
            complaints(down + unreadableAnswers + notExplained + refusals)
        )
    }

    @Test fun anAnswerThatSaysTheGrantIsGoneTellsTheListenerToSignInAgain() {
        assertEquals(emptyList<String>(), complaints(grantGone))
    }

    @Test fun aRequestThatIsRefusedWithAFreshTokenDoesNotNeedASignIn() {
        val fresh = Answer(
            200,
            """{"access_token":"new","expires_in":3600}""",
            Problem.SESSION_EXPIRED,
            401
        )
        val ended = renew(fresh, ran) { MockResponse().setResponseCode(401).setBody("{}") }
        val told = ended.error as ServiceException
        assertEquals(401, told.status)
        assertFalse("TIDAL has just renewed the session", told.needsSignIn)
    }

    // Fixes: Message to sign in again and failed downloads during a short outage of TIDAL
    @Test fun aRenewalThatARefusedTokenForcesIsToldAsWhatItIsToo() {
        // The session has not run out, so only the 401 of the first request makes the renewal.
        val ended = renew(server(503, page, Problem.HTTP_SERVER), valid) {
            MockResponse().setResponseCode(401)
        }
        val told = ended.error as? ServiceException
        assertEquals(Problem.HTTP_SERVER, told?.problem)
        assertEquals(valid, ended.session)
        assertEquals("the request, then the renewal", 2, ended.requests)
    }
}
