package io.github.yyan115.opentune

/**
 * What the StrictMode checks of the device tests report, and the part of it that does not fail a
 * test. The checks are in DeviceChecks. This file has no Android classes, so that unit tests
 * read it too.
 */
object KnownFindings {
    private const val APP = "io.github.yyan115.opentune."
    private val checks = listOf(
        "KnownFindings",
        "DeviceChecks",
        "StrictChecks",
        "CheckedTestRunner"
    )

    /**
     * A violation of StrictMode: its kind, such as DiskReadViolation, and its frames. A leaked
     * object is reported by the thread that finds it, so its frames are the ones of the place that
     * opened it ([opened]) and not the ones of [stack].
     */
    class Finding(val kind: String, stack: List<String>, opened: List<String>? = null) {
        val frames = opened ?: stack

        /** The class and method of the first frame in the app or in its tests, or null. */
        val appFrame: String? = frames.firstOrNull { frame ->
            frame.startsWith(APP) && checks.none { "$APP$it" in frame }
        }?.substringBefore('(')

        fun at(frame: String) = frames.any { it.substringBefore('(') == frame }
    }

    /** A fault of the app that needs a larger change than a fix of the checks. */
    class Fault(
        /** The frame of the app that breaks the rule, as class and method. */
        val frame: String,
        /** The simple names of the violations that it causes, such as DiskReadViolation. */
        val kinds: Set<String>,
        /** A line of the file of that frame that causes the violation, as the file has it. */
        val line: String,
        /** The call of Android that broke the rule, and the frame of the app that made it. */
        val stack: List<String>,
        val reason: String
    )

    /** A violation that Android or the test code causes. */
    class Cause(val kind: String, val frame: String, val reason: String)

    /**
     * What Android and the test code cause. Each entry is the narrowest rule that leaves the
     * violation out, and says why.
     */
    val android = listOf(
        Cause(
            "DiskReadViolation",
            "io.github.yyan115.opentune.preview.ThemePreviewActivity.onCreate",
            "The preview screen of the debug app, which is not in the release app, reads the " +
                "folder of its sample pictures on its main thread when a test opens it."
        ),
        Cause(
            "DiskReadViolation",
            "com.google.android.apps.common.testing.accessibility.framework.strings." +
                "AndroidXMLResourceBundle\$Control.newBundle",
            "The accessibility checks of Google load their texts from a file of their library on " +
                "the main thread, where they check the views."
        )
    )

    private fun known(finding: Finding) = KnownFaults.all.any {
        finding.kind in it.kinds && finding.appFrame == it.frame
    } || android.any { it.kind == finding.kind && finding.at(it.frame) }

    /**
     * The failure for the violations of one test, or null when no violation is left after the
     * known ones. It names each violation with its stack.
     */
    fun problem(test: String, found: List<Finding>): AssertionError? {
        val unknown = found.filterNot(::known)
        if (unknown.isEmpty()) return null
        // The same violation again and again is named once.
        val text = unknown.groupBy { it.kind to it.frames }.entries.joinToString(
            "\n"
        ) { (key, same) ->
            val times = if (same.size > 1) " (${same.size} times)" else ""
            "StrictMode in $test: ${key.first}$times\n" +
                key.second.take(MAX_FRAMES).joinToString("\n") { "    at $it" }
        }
        return AssertionError(text)
    }

    private const val MAX_FRAMES = 30
}
