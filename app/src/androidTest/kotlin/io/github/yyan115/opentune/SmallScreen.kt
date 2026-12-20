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
        before = ScreenOverride.read()
        ScreenOverride.shell("wm size $size")
        ScreenOverride.shell("wm density $density")
        Thread.sleep(1_000)
    }

    override fun after() {
        before?.restore()
        Thread.sleep(500)
    }
}
