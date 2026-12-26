package io.github.yyan115.opentune.threads

import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.data.CachedSession
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.Test

/**
 * The account session is read by the client of the service on its threads and changed by the
 * sign-in and the sign-out. What was written last is read, also by the next start of the app, and
 * a session that was cleared does not come back.
 */
class CachedSessionThreadsTest {
    /** The storage without Android and without a key. It holds a session from an earlier start. */
    private class Memory : CachedSession.Storage {
        @Volatile private var stored: Session? = session(0)

        override fun load() = CachedSession.Stored(stored)

        override fun save(session: Session) {
            stored = session
        }

        override fun remove() {
            stored = null
        }
    }

    @Param(name = "user", gen = IntGen::class, conf = "1:3")
    class Checked {
        private val memory = Memory()
        private val session = CachedSession(memory)

        @Operation fun read() = session.read()?.userId

        @Operation fun write(@Param(name = "user") user: Int) = session.write(session(user))

        @Operation fun clear() = session.clear()

        @Operation fun readAfterRestart() = CachedSession(memory).read()?.userId
    }

    /** What the store must be: one value. */
    class Sequential {
        private var user: String? = "0"
        fun read() = user
        fun write(user: Int) {
            this.user = "$user"
        }
        fun clear() {
            user = null
        }
        fun readAfterRestart() = user
    }

    @Test fun modelChecking() = ModelChecks.check(Checked::class, Sequential::class)

    private companion object {
        fun session(user: Int) = Session("access $user", "refresh $user", 1_000L, "$user", "US")
    }
}
