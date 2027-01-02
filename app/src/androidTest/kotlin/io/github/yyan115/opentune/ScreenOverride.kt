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
    /** The size and the density that the display runs with. */
    data class Screen(val width: Int, val height: Int, val density: Int) {
        val smallestWidthDp get() = minOf(width, height) * 160 / density
    }

    /**
     * Puts back the size and the density that were set when this was read, or none when none was
     * set, and waits until the bars of the system are done with the change. The density comes
     * first: with the density of a small screen, the size of a phone would be a large screen for a
     * moment.
     */
    fun restore() = SystemBarWindows.settleAfter {
        shell("wm density ${density ?: "reset"}")
        shell("wm size ${size ?: "reset"}")
    }

    companion object {
        /** What is set over the display now. */
        fun read() = ScreenOverride(value("size"), value("density"))

        /**
         * Sets a [size], such as "720x1280", and a [density] over those of the display, and waits
         * until the bars of the system are done with the change.
         */
        fun set(size: String, density: String) = SystemBarWindows.settleAfter {
            shell("wm size $size")
            shell("wm density $density")
            // A size can be less than was asked for, because Android limits it to twice the size
            // that the display was built with.
            check(now().density.toString() == density) {
                "Android did not take the density $density"
            }
        }

        /**
         * Sets the size and the density of [wanted] over those of the display, and waits until the
         * bars of the system are done with the change. A display accepts at most twice its
         * physical size on some system versions, so a larger screen is set with fewer pixels and
         * the same size in dp, which gives the same layout. Gives the screen that was set.
         */
        fun fit(wanted: Screen): Screen {
            var set = wanted
            SystemBarWindows.settleAfter {
                shell("wm size ${wanted.width}x${wanted.height}")
                val taken = now()
                if (taken.width != wanted.width || taken.height != wanted.height) {
                    val scale = minOf(
                        taken.width.toDouble() / wanted.width,
                        taken.height.toDouble() / wanted.height
                    )
                    set = Screen(
                        (wanted.width * scale).toInt(),
                        (wanted.height * scale).toInt(),
                        (wanted.density * scale).toInt()
                    )
                    shell("wm size ${set.width}x${set.height}")
                }
                shell("wm density ${set.density}")
            }
            return set
        }

        /** What the display runs with now. Android prints the value in force as the last line. */
        fun now(): Screen {
            fun inForce(of: String) =
                shell("wm $of").trim().lines().last().substringAfter(":").trim()
            val (width, height) = inForce("size").split("x").map(String::toInt)
            return Screen(width, height, inForce("density").toInt())
        }

        /**
         * The line that Android prints for a value that is set over the one of the display, such as
         * "Override size: 720x1280".
         */
        private fun value(of: String): String? = shell("wm $of").lineSequence().firstOrNull {
            it.startsWith("Override")
        }?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() }

        @IgnorableReturnValue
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
