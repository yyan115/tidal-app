package io.github.yyan115.opentune.threads

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.PkceLogin
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.data.SecureSessionStore
import javax.crypto.spec.SecretKeySpec
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The store of the account session and of the other secrets is used by the client of the service
 * on its threads, by the screen of the sign-in and by the settings. Whatever was written last is
 * read, and what was cleared is gone. The key of the keystore is a fixed key of a test.
 */
@RunWith(LincheckRobolectricRunner::class)
@Config(application = Application::class)
class SessionStoreThreadsTest {
    /** What the store must be: three values, one thread at a time. */
    class Sequential {
        private var session: Session? = null
        private var token: String? = null
        private var login: PkceLogin? = null
        fun write(n: Int) {
            session = session(n)
        }
        fun read() = session
        fun clear() {
            session = null
        }
        fun setToken(n: Int) {
            token = "token $n"
        }
        fun token() = token
        fun savePkce(n: Int) {
            login = login(n)
        }
        fun pendingPkce() = login
        fun clearPkce() {
            login = null
        }
    }

    private val calls = listOf(
        Call<SecureSessionStore, Sequential>("write(1)", { it.write(session(1)) }) { it.write(1) },
        Call("write(2)", { it.write(session(2)) }) { it.write(2) },
        Call("read()", { it.read() }) { it.read() },
        Call("clear()", { it.clear() }) { it.clear() },
        Call("setToken(1)", { it.setScrobbleToken("token 1") }) { it.setToken(1) },
        Call("setToken(2)", { it.setScrobbleToken("token 2") }) { it.setToken(2) },
        Call("token()", { it.scrobbleToken() }) { it.token() },
        Call("savePkce(1)", { it.savePkce(login(1)) }) { it.savePkce(1) },
        Call("pendingPkce()", { it.pendingPkce() }) { it.pendingPkce() },
        Call("clearPkce()", { it.clearPkce() }) { it.clearPkce() }
    )

    @Before fun enabled() = AndroidThreadChecks.assumeEnabled()

    private fun create(): SecureSessionStore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Every run starts with nothing stored.
        context.getSharedPreferences(
            "private_session",
            Context.MODE_PRIVATE
        ).edit().clear().commit()
        return SecureSessionStore(context) { SecretKeySpec(ByteArray(KEY_BYTES), "AES") }
    }

    @Test fun stress() {
        val scenarios = ThreadHistories.scenarios(calls, ThreadHistories.count(SCENARIOS))
        ThreadHistories.check(scenarios, INVOCATIONS, ::create, { Sequential() })
    }

    private companion object {
        const val SCENARIOS = 8
        const val INVOCATIONS = 100
        const val KEY_BYTES = 16
        fun session(n: Int) = Session("access $n", "refresh $n", 1_000L * n, "user $n", "US")

        fun login(n: Int) = PkceLogin(
            "https://login.example/$n",
            "verifier $n",
            "state $n",
            "unique $n",
            Long.MAX_VALUE
        )
    }
}
