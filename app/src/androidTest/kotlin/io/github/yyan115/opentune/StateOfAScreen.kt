package io.github.yyan115.opentune

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry

/**
 * The state of the [screen]. ActivityScenario has a state of its own, and asking for it throws
 * while Android changes it, so a test that waits for a state asks the screen itself.
 */
internal fun stateOf(screen: LifecycleOwner): Lifecycle.State {
    var state = Lifecycle.State.INITIALIZED
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        state = screen.lifecycle.currentState
    }
    return state
}
