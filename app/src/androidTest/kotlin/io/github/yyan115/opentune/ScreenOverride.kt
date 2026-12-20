package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry

/**
 * The size and the density that are set over those of the display.
 *
 * A run of the device tests can give the device a screen of its own before the tests start. A test
 * that changes the screen reads what is set before it and puts that back, so the rest of the run
 * keeps the screen of the run and does not fall back to the screen the device was built with.
 */
class ScreenOverride private constructor(val size: String?, val density: String?) {
    /**
     * Puts back the size and the density that were set when this was read, or none when none was
     * set.
     */
    fun restore() {
        shell("wm size ${size ?: "reset"}")
        shell("wm density ${density ?: "reset"}")
    }

    companion object {
        /** What is set over the display now. */
        fun read() = ScreenOverride(value("size"), value("density"))

        /**
         * The line that Android prints for a value that is set over the one of the display, such as
         * "Override size: 720x1280".
         */
        private fun value(of: String): String? = shell("wm $of").lineSequence().firstOrNull {
            it.startsWith("Override")
        }?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() }

        internal fun shell(command: String): String =
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                command
            ).use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use {
                    it.readBytes().decodeToString()
                }
            }
    }
}
