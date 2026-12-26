package io.github.yyan115.opentune

import org.junit.rules.ExternalResource

/**
 * Makes the display of the device small for the length of a test and puts back what was set before,
 * so that a list is longer than the screen on any device that runs the test. Put it around the rule
 * that starts the activity.
 */
class SmallScreen(private val size: String = "480x854", private val density: String = "240") :
    ExternalResource() {
    private var before: ScreenOverride? = null

    override fun before() {
        val found = ScreenOverride.read()
        before = found
        // JUnit does not call after() when before() fails, and the tests after this one would run
        // on the wrong screen.
        runCatching { ScreenOverride.set(size, density) }.onFailure { failure ->
            runCatching(found::restore).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    override fun after() {
        before?.restore()
    }
}
