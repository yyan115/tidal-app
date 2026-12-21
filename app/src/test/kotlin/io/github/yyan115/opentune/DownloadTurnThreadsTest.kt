package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Downloads
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.jetbrains.lincheck.Lincheck
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The turn of a song in the download queue is cancelled by the screen and committed by the worker,
 * on two threads. A cancel is accepted until the song is committed, and a commit is accepted until
 * the song was cancelled, so that a song that left the queue is never saved and a song that is
 * saved is never cancelled. The transfer is told to stop by every accepted cancel.
 */
@UnstableApi
@RunWith(LincheckRobolectricRunner::class)
@Config(application = Application::class)
class DownloadTurnThreadsTest {
    /** A turn with the number of times that its transfer was told to stop. */
    class Probe(val turn: Downloads.Turn, val interruptions: AtomicInteger)

    /** What the turn must be: one step at a time. */
    class Sequential {
        private var cancelled = false
        private var committed = false
        private var interruptions = 0
        fun cancel(): Boolean {
            if (committed) return false
            cancelled = true
            interruptions++
            return true
        }
        fun commit(): Boolean {
            if (cancelled) return false
            committed = true
            return true
        }
        fun cancelled() = cancelled
        fun interruptions() = interruptions
    }

    private val calls = listOf(
        Call<Probe, Sequential>("cancel()", { it.turn.cancel() }) { it.cancel() },
        Call("commit()", { it.turn.commit() }) { it.commit() },
        Call("cancelled", { it.turn.cancelled }) { it.cancelled() },
        Call("interruptions", { it.interruptions.get() }) { it.interruptions() }
    )

    private lateinit var downloads: Downloads

    /**
     * The app of the test is not started, because its start runs threads of its own, which load
     * classes while Lincheck changes them. The base context is the one of Robolectric.
     */
    @Before fun open() {
        AndroidThreadChecks.assumeEnabled()
        val app = OpenTuneApp()
        val attach = ContextWrapper::class.java.getDeclaredMethod(
            "attachBaseContext",
            Context::class.java
        )
        attach.isAccessible = true
        attach.invoke(app, ApplicationProvider.getApplicationContext<Context>())
        downloads = Downloads(app)
    }

    private fun create(): Probe {
        val turn = downloads.Turn(Track("t1", "Song", "Artist"))
        val interruptions = AtomicInteger()
        turn.interrupt = { interruptions.incrementAndGet() }
        return Probe(turn, interruptions)
    }

    @Test fun stress() {
        val scenarios = ThreadHistories.scenarios(calls, ThreadHistories.count(SCENARIOS))
        ThreadHistories.check(scenarios, INVOCATIONS, ::create, { Sequential() })
    }

    private companion object {
        const val SCENARIOS = 8
        const val INVOCATIONS = 300
    }
}
