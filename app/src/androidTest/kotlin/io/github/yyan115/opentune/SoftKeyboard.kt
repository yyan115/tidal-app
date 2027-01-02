package io.github.yyan115.opentune

import org.junit.rules.ExternalResource

/**
 * Shows the keyboard on the screen for the length of a test, and puts back what was set before. An
 * emulator has a hardware keyboard, and Android then leaves the keyboard off the screen unless this
 * setting is on.
 */
class SoftKeyboard : ExternalResource() {
    private var before = ""

    override fun before() {
        before = ScreenOverride.shell("settings get secure $SETTING").trim()
        ScreenOverride.shell("settings put secure $SETTING 1")
    }

    override fun after() {
        ScreenOverride.shell(
            if (before.isEmpty() || before == "null") {
                "settings delete secure $SETTING"
            } else {
                "settings put secure $SETTING $before"
            }
        )
    }

    companion object {
        private const val SETTING = "show_ime_with_hard_keyboard"

        /** Android builds the keyboard anew, with the size that the screen has now. */
        fun renew() {
            val keyboard = ScreenOverride.shell("settings get secure default_input_method").trim()
            for (step in listOf("disable", "enable", "set")) {
                ScreenOverride.shell("ime $step $keyboard")
            }
        }
    }
}
