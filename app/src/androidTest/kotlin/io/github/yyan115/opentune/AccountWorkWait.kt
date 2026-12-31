package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.viewModelScope
import io.github.yyan115.opentune.ui.MainViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job

/**
 * How much work [model] does for the account and has not ended, such as a request to TIDAL with
 * what follows from its answer. The model holds it below a job of its scope that runs nothing
 * itself.
 */
internal fun accountWork(model: MainViewModel): Int =
    model.viewModelScope.coroutineContext.job.children.filter { it !is CoroutineScope }
        .flatMap { it.children }.count { !it.isCompleted }

/** Waits until the app has done all the work for the account that it has begun. */
internal fun ComposeTestRule.waitForTheWork(model: MainViewModel) =
    waitUntil(30_000) { accountWork(model) == 0 }
