package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Random runs of two listeners on one phone. A run is made by a seeded [Random], so the same seed
 * makes the same run. A listener uses the app, and the sign-out and the next sign-in come at any
 * moment: while requests wait for a slow connection, while they fail, while the token is renewed,
 * twice in a row, over an account that is still there, after a session that was lost, and with the
 * end of the app in between.
 *
 * After every step the search of [TwoAccounts] finds nothing of an account that is not signed in,
 * neither in memory, nor on the device, nor in a request that was sent since it went.
 *
 * A fault names the seed and the steps. The full sweep of the night, which sets FAULT_SWEEP to
 * full, makes more runs. The environment variable ACCOUNT_SEED runs the seeds that it lists, and
 * ACCOUNT_SEEDS and ACCOUNT_STEPS make longer runs.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OtherAccountRunsTest {
    @get:Rule internal val nothingThrown = NothingThrown()

    private val phone = TwoAccounts()
    private val accounts = listOf(MarkedAccount.first, MarkedAccount.second)

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    @Test fun nothingOfAnAccountIsLeftAfterAnyStep() {
        val seeds: Iterable<Long> = System.getenv("ACCOUNT_SEED")?.split(',')?.map(String::toLong)
            ?: (0L until (setting("ACCOUNT_SEEDS") ?: SEEDS))
        // A fault can leave something for the next run, so the first ones say the most.
        val faults = seeds.asSequence().mapNotNull { seed -> Run(seed).fault() }.take(FAULTS)
        assertEquals("The first faults of the runs", "", faults.joinToString("\n\n"))
    }

    private inner class Run(private val seed: Long) {
        private val random = Random(seed)
        private val steps = mutableListOf<String>()
        private var present: MarkedAccount? = null

        /** The number of requests before the account signed in that is there. */
        private var sentBefore = 0

        /** The accounts that went before another one signed in. */
        private val replaced = HashSet<MarkedAccount>()

        fun fault(): String? {
            repeat((setting("ACCOUNT_STEPS") ?: STEPS).toInt()) {
                val left = try {
                    step()
                    left()
                } catch (failed: AssertionError) {
                    listOf(failed.toString())
                }
                if (left.isNotEmpty()) {
                    end()
                    return "Seed $seed after the steps:\n${steps.joinToString("\n")}\nleft:\n" +
                        left.distinct().take(MOST).joinToString("\n") { it.take(SIGNS) }
                }
            }
            end()
            return null
        }

        private fun end() {
            phone.tidal.before = {}
            if (phone.tidal.client.signedIn) phone.signOut()
        }

        private fun step() {
            val account = present
            when (random.nextInt(100)) {
                in 0..14 -> network()
                in 15..34 -> if (account == null) enter() else leave()
                in 35..39 -> enter()
                in 40..43 -> loseSession()
                in 44..48 -> kill()
                else -> if (account == null) enter() else use(account)
            }
        }

        private fun use(account: MarkedAccount) {
            steps += phone.useSomething(random, account)
            if (random.nextInt(4) == 0) phone.pages.load(phone.routes(account).random(random))
            // The next step comes at once, or while the requests of this one run.
            repeat(random.nextInt(4)) { phone.turn() }
        }

        private fun <T> List<T>.random(random: Random) = this[random.nextInt(size)]

        /** How the connection is from here on. */
        private fun network() {
            val kind = listOf("good", "slow", "lost", "renews").random(random)
            steps += "the connection: $kind"
            val wait = 5L + random.nextInt(60)
            phone.tidal.before = {
                if (kind == "slow") Thread.sleep(wait)
                if (kind == "lost") throw IOException("Connection reset")
            }
            if (kind == "renews") phone.tidal.expire()
        }

        private fun leave() {
            steps += "sign out"
            present = null
            phone.model.signOut()
            // A second tap on the button.
            if (random.nextInt(4) == 0) phone.model.signOut()
            repeat(random.nextInt(4)) { phone.turn() }
        }

        private fun enter() {
            val account = accounts.random(random)
            steps += "sign in ${account.word}"
            val failure = phone.trySignIn(account)
            if (failure != null) {
                steps += "  which failed: $failure"
                // The request for the token named the account that asked for it.
                sentBefore = phone.tidal.sent.size
                if (!phone.tidal.client.signedIn) present = null
                return
            }
            replaced += accounts.filter { it != account }
            replaced -= account
            if (present != account) sentBefore = phone.tidal.sent.size
            present = account
        }

        private fun loseSession() {
            steps += "the session is lost"
            phone.tidal.loseSession()
            present = null
        }

        private fun kill() {
            steps += "the app ends and starts again"
            phone.killAndStartAgain()
            phone.turn()
            phone.settle()
            if (!phone.tidal.client.signedIn) present = null
        }

        /**
         * What is left of the accounts that are not there, once the sign-out that runs is over.
         * Some steps follow without that, so that they come while it runs.
         */
        private fun left(): List<String> {
            val mixed = phone.tidal.mixed()
            if (random.nextInt(3) == 0) return mixed
            phone.settle()
            val gone = accounts.filter { it != present && it in replaced }
            val shown = gone.flatMap(phone::shown)
            phone.passTheWaits()
            return mixed + shown + gone.flatMap { phone.places(it, sentBefore, another = true) }
        }
    }

    private companion object {
        /** The seeds of the runs. They are fixed, so that a run can be repeated. */
        val SEEDS = if (System.getenv("FAULT_SWEEP") == "full") 40L else 5L
        const val STEPS = 40L
        const val FAULTS = 3
        const val MOST = 12
        const val SIGNS = 300

        fun setting(name: String) = System.getenv(name)?.toLongOrNull()
    }
}
