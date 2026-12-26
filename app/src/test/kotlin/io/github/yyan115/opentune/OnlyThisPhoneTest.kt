package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.UpdateChecker
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** No request of a client leaves the phone while the rule is in place, and the rule names it. */
class OnlyThisPhoneTest {
    private val asked = CopyOnWriteArrayList<String>()
    private val phone = OnlyThisPhone { host, by -> asked += "$host by $by" }

    private fun inPlace(use: () -> Unit) = phone.apply(
        object : Statement() {
            override fun evaluate() = use()
        },
        Description.EMPTY
    ).evaluate()

    /** A client with a step of its own, as the client of the app has. */
    private fun client() =
        OkHttpClient.Builder().addInterceptor { it.proceed(it.request()) }.build()

    @Test fun aRequestToAnotherServerFailsAndIsNamed() = inPlace {
        val request = Request.Builder().url("https://example.org/a").build()
        // The app asks from threads of its own, on which no runner of the tests is further out.
        assertThrows(IOException::class.java) {
            runBlocking(Dispatchers.IO) { client().newCall(request).execute() }
        }
        assertEquals(listOf("example.org by OnlyThisPhoneTest"), asked)
    }

    @Test fun theCheckForANewReleaseIsNamedByTheClassThatAsksAndNotByAStepOfTheClient() = inPlace {
        val failures = CopyOnWriteArrayList<String>()
        val checker = UpdateChecker(client(), { detail, _ -> failures += detail })
        assertNull(runBlocking { checker.newer("0.0.1") })
        assertEquals(listOf("api.github.com by UpdateChecker"), asked)
        assertEquals(listOf("no answer"), failures)
    }

    @Test fun theWayToTheServersOfThePhoneIsOpen() = inPlace {
        val selector = ProxySelector.getDefault()
        for (host in listOf("127.0.0.1", "localhost", "[::1]")) {
            assertEquals(
                host,
                listOf(Proxy.NO_PROXY),
                selector.select(URI("http://$host:8080/v1/"))
            )
        }
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun aClientFromBeforeTheRuleIsKnownAndTheOldWayIsBackAfterIt() {
        val before = ProxySelector.getDefault()
        val old = client()
        inPlace {
            assertFalse(phone.holds(old.proxySelector))
            assertTrue(phone.holds(client().proxySelector))
        }
        assertSame(before, ProxySelector.getDefault())
    }

    @Test fun theChecksOfTheDeviceTestsStillSeeEveryServer() {
        val before = ProxySelector.getDefault()
        val servers = SeenServers()
        ProxySelector.setDefault(ConnectionRecorder(before, servers))
        try {
            inPlace {
                val ways = ProxySelector.getDefault().select(URI("https://example.org/a"))
                assertFalse("The way out stays closed", Proxy.NO_PROXY in ways)
            }
            assertEquals(listOf("example.org"), servers.take().map { it.host })
        } finally {
            ProxySelector.setDefault(before)
        }
    }

    @Test fun theClassesThatATouchCanMakeAskAreInTheApp() {
        val reader = File("../scripts/monkey_holder.py").readText()
        val names = Regex("STARTED_BY_TOUCH = \\{(.*)}").find(reader)!!.groupValues[1]
        val classes = Regex("\"(\\w+)\":").findAll(names).map { it.groupValues[1] }.toList()
        assertEquals(listOf("UpdateChecker", "Scrobbler"), classes)
        classes.forEach {
            val source = File("src/main/kotlin/io/github/yyan115/opentune/data/$it.kt")
            assertTrue(it, "class $it(" in source.readText())
        }
    }
}
