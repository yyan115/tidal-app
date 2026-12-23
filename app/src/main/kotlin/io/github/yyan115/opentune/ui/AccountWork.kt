package io.github.yyan115.opentune.ui

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The work that a model does for the account that is signed in, such as a request to TIDAL and what
 * follows from its answer. It runs in the [scope] of the model, and a sign-out ends all of it, so
 * that nothing of the account arrives after the account is gone. It is used on the main thread.
 */
internal class AccountWork(private val scope: CoroutineScope) {
    private var jobs = begin()

    private fun begin() = SupervisorJob(scope.coroutineContext[Job])

    @IgnorableReturnValue
    fun launch(
        context: CoroutineContext = EmptyCoroutineContext,
        work: suspend CoroutineScope.() -> Unit
    ): Job = scope.launch(context + jobs, block = work)

    /** Ends the work. The result is over once every part of it has stopped. */
    fun end(): Job = jobs.also {
        it.cancel()
        jobs = begin()
    }
}
