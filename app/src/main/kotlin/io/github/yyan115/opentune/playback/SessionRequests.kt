package io.github.yyan115.opentune.playback

import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.ui.AccountWork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * Answers the requests of controllers, such as the app of a car that picks a song or opens a list.
 * Media3 expects a failed future for a request that failed, and it answers the controller with an
 * error. An exception that leaves a callback, or the coroutine of a request, ends the app, and the
 * controller waits for an answer that never comes. A failure is written to the debug log as a
 * fault of the car lists, named by [what].
 */
internal class SessionRequests(private val log: DebugLog, scope: CoroutineScope) {
    private val ofAccount = AccountWork(scope)

    /**
     * Ends the requests that wait for their answer. A sign-out calls it, so that no song of the
     * account reaches the player afterwards. The job is over when all of them have stopped.
     */
    fun end(): Job = ofAccount.end()

    /** The answer of a request that [work] reads at once. */
    fun <T> now(what: String, work: () -> T): ListenableFuture<T> = try {
        Futures.immediateFuture(work())
    } catch (error: Exception) {
        log.fault(Fault.CAR_BROWSE_FAILED, what, error)
        Futures.immediateFailedFuture(error)
    }

    /**
     * The answer of a request that [work] reads in the scope of the service. A controller that
     * gives up cancels the future, and the work ends with it.
     */
    fun <T> later(what: String, work: suspend () -> T): ListenableFuture<T> {
        val answer = SettableFuture.create<T>()
        val job = ofAccount.launch {
            try {
                answer.set(work())
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                answer.cancel(false)
                throw cancelled
            } catch (error: Exception) {
                log.fault(Fault.CAR_BROWSE_FAILED, what, error)
                answer.setException(error)
            }
        }
        answer.addListener({ if (answer.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return answer
    }
}
