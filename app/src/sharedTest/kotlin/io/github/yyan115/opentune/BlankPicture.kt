package io.github.yyan115.opentune

import android.graphics.Bitmap

/**
 * A picture of the screen that shows one colour from edge to edge. The bars of the system have
 * icons on every screen of the app, so such a picture does not show the app. Emulators of Android
 * 15 gave a black one now and then, and the texts of the screen were named as hard to read.
 */
internal object BlankPicture {
    private const val STEP = 6

    /** The one colour of [bitmap], or null when it shows more than one. */
    fun colourOf(bitmap: Bitmap): Int? {
        val first = bitmap.getPixel(0, 0)
        for (y in 0 until bitmap.height step STEP) {
            for (x in 0 until bitmap.width step STEP) {
                if (bitmap.getPixel(x, y) != first) return null
            }
        }
        return first
    }

    /**
     * The problems that were [found] in a picture of one [colour], with what the system says about
     * the screen before them. Without a problem, or with a picture of more than one colour, they
     * are returned as they are.
     */
    fun explained(found: List<String>, colour: Int?): List<String> =
        if (found.isEmpty() || colour == null) found else listOf(state(colour)) + found

    /** Which window has the focus, whether the screen is on and what lies over the app. */
    private fun state(colour: Int): String {
        val focus = lines("dumpsys window displays", "mCurrentFocus", "mFocusedApp").take(2)
        val power = lines("dumpsys power", "mWakefulness=", "Display Power").take(2)
        val covers = lines(
            "dumpsys SurfaceFlinger --list",
            "Background",
            "ColorFade",
            "Dim",
            "Screenshot",
            "Transition",
            "animation"
        ).take(4)
        return listOf(
            "the whole picture is #%06X, with the bars of the system".format(colour and 0xFFFFFF),
            "focus: ${focus.joinToString()}",
            "power: ${power.joinToString()}",
            "layers: ${covers.joinToString()}"
        ).joinToString("\n", postfix = "\n")
    }

    private fun lines(command: String, vararg words: String): Sequence<String> =
        BottomStrip.shell(command).lineSequence().map(String::trim)
            .filter { line -> words.any { it in line } }.distinct()
}
