package io.github.yyan115.opentune

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.accessibility.disableAccessibilityChecks
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.checks.TextContrastCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import java.util.Locale
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher

/**
 * The accessibility checks of Google's Accessibility Test Framework, run on the screen that a
 * device test shows. This is the one place where they are switched on. [LayoutRules.problems]
 * calls it, and every screen test asks [LayoutRules] for the problems of its screen, so a screen
 * test that is added later is held to these checks as well.
 *
 * Compose runs the checks on Android 14 and later. On an older version [findings] is empty.
 */
object AccessibilityChecks {
    /** The first Android version on which Compose can run the checks. */
    const val FIRST_VERSION = 34

    /** One result of a check: the check, the element that it names and what it says. */
    data class Finding(val check: String, val element: String, val message: String) {
        /** Where the element is on the screen, for the person who reads a failure. */
        var bounds = ""

        /** The same place as a rectangle, to find the control that the element stands for. */
        var screenBounds = android.graphics.Rect()
    }

    /**
     * A finding that is known and waits for a decision of the owner. The list [known] may only
     * shrink: [AccessibilityKnownFindingsTest] fails when an entry no longer occurs, and
     * [problems] reports a finding that no entry names. [state], [width], [height] and [scale]
     * give a setting of [screen] in which the finding occurs. [width] and [height] are in dp, and
     * the test of the list shows the setting in that size on every screen of a run.
     */
    data class Known(
        val screen: String,
        val state: String,
        val element: String,
        val check: String,
        val message: String,
        val reason: String,
        val width: Int = 393,
        val height: Int = 852,
        val scale: Float = 1f
    ) {
        fun names(finding: Finding) = finding.check == check && finding.element == element &&
            finding.message == message
    }

    private const val SAME_TEXT = "Two controls are spoken with the same text. A text of its own " +
        "for each needs a new string."

    private fun twice(text: String) =
        "This clickable item's speakable text: \"$text\" is identical to that of # other item(s)."

    /**
     * The findings that the owner decides, because a fix changes the text that is spoken or a
     * string that does not exist yet.
     */
    val known = listOf(
        Known(
            "SearchScreen",
            "results",
            "View (no name)",
            "DuplicateSpeakableTextCheck",
            twice("Tracks"),
            SAME_TEXT,
            width = 320,
            height = 568
        ),
        Known(
            "SearchScreen",
            "results",
            "View (no name)",
            "DuplicateSpeakableTextCheck",
            twice("Albums"),
            SAME_TEXT,
            width = 600,
            height = 960
        ),
        Known(
            "SearchScreen",
            "results",
            "View (no name)",
            "DuplicateSpeakableTextCheck",
            twice("Artists"),
            SAME_TEXT,
            width = 600,
            height = 960
        ),
        Known(
            "SearchScreen",
            "results",
            "View (no name)",
            "DuplicateSpeakableTextCheck",
            twice("View all"),
            SAME_TEXT,
            width = 600,
            height = 960
        ),
        Known(
            "PermissionsPage",
            "default",
            "View setup-allow",
            "DuplicateSpeakableTextCheck",
            twice("Allow"),
            SAME_TEXT
        ),
        Known(
            "SetupScreen",
            "default",
            "View setup-allow",
            "DuplicateSpeakableTextCheck",
            twice("Allow"),
            SAME_TEXT
        ),
        Known(
            "CreditsSheet",
            "many credits",
            "TextView Another",
            "DuplicateSpeakableTextCheck",
            twice("Another"),
            "The same name stands under several roles, as the credits of an album have it. A " +
                "text of its own for each needs a new string."
        )
    )

    /**
     * The checks that are left out, because their result is wrong for a Compose screen. They are
     * matched by the class of the check and nothing else.
     *
     * - [TouchTargetSizeCheck] measures the area that the element is drawn on. Compose widens the
     *   area that reacts to a touch to 48 dp around a smaller control, so the check names
     *   controls that are large enough. The size of the touch area is held by the layout rules.
     * - [TextContrastCheck] estimates the colours from a picture of the screen. It names the
     *   label of a disabled control, which is dimmed on purpose, and the text under the edge of
     *   the screen, where it takes the colour of the bar of the system for the colour of the
     *   background. [Readability] measures the contrast of the same screens from the picture of
     *   the screen, and leaves out the same disabled controls.
     */
    private val leftOut = setOf(
        TouchTargetSizeCheck::class.java,
        TextContrastCheck::class.java
    )

    private val isLeftOut = object : TypeSafeMatcher<AccessibilityViewCheckResult>() {
        override fun matchesSafely(result: AccessibilityViewCheckResult) =
            result.sourceCheckClass in leftOut ||
                result.accessibilityHierarchyCheck in leftOut

        override fun describeTo(description: Description) {
            description.appendText("a check that is left out")
        }
    }

    /** Milliseconds that the checks took in this run, for the report of a test. */
    @Volatile var milliseconds = 0L
        private set

    /**
     * The checks that read the text of a control. An edge that cuts a control can cut its text, and
     * then the check finds none.
     */
    private val readText = setOf("SpeakableTextPresentCheck", "DuplicateSpeakableTextCheck")

    /**
     * Every error and warning that the checks find on the screen now. A finding about the text of
     * a control that an edge cuts is left out, because the control is whole after a scroll and
     * judged then.
     */
    fun findings(compose: ComposeTestRule): List<Finding> {
        // Two controls can have the same name, so the findings are made distinct only after the
        // cut ones are gone.
        return uncut(compose, checked(compose)).distinct()
    }

    /** What the checks say, with the findings about the text of a cut control. */
    internal fun checked(compose: ComposeTestRule): List<Finding> {
        if (Build.VERSION.SDK_INT < FIRST_VERSION) return emptyList()
        return run(compose)
    }

    private fun uncut(compose: ComposeTestRule, found: List<Finding>): List<Finding> {
        if (found.none { it.check in readText }) return found
        val cut = CutControls.shown(compose)
        return found.filterNot { it.check in readText && CutControls.names(it, cut) }
    }

    /**
     * The findings that no entry of [known] names, worded for a failure. A finding is looked up
     * among the entries of [screen], or among all entries when no screen is given.
     */
    fun problems(compose: ComposeTestRule, screen: String? = null): List<String> {
        val entries = known.filter { screen == null || it.screen == screen }
        return findings(compose).filter { finding ->
            entries.none { it.names(finding) }
        }.map { "accessibility check ${it.check}: ${it.element} at ${it.bounds}: ${it.message}" }
    }

    @RequiresApi(FIRST_VERSION)
    private fun run(compose: ComposeTestRule): List<Finding> {
        val results = mutableListOf<AccessibilityViewCheckResult>()
        val validator = AccessibilityValidator()
            .setRunChecksFromRootView(true)
            .setSuppressingResultMatcher(isLeftOut)
            // The listener reads the results, so that a screen with several findings reports all
            // of them. An exception would stop at the first.
            .setThrowExceptionForErrors(false)
            .addCheckListener(
                AccessibilityValidator.AccessibilityCheckListener { _, found -> results += found }
            )
        compose.waitForIdle()
        val started = System.currentTimeMillis()
        compose.enableAccessibilityChecks(validator)
        try {
            compose.onAllNodes(isRoot()).onFirst().tryPerformAccessibilityChecks()
        } finally {
            compose.disableAccessibilityChecks()
            milliseconds += System.currentTimeMillis() - started
        }
        return results.filter {
            it.type == AccessibilityCheckResultType.ERROR ||
                it.type == AccessibilityCheckResultType.WARNING
        }.map(::finding)
    }

    private fun finding(result: AccessibilityViewCheckResult): Finding {
        val element = result.element
        val name = listOf(
            element?.contentDescription?.toString(),
            element?.text?.toString(),
            element?.testTag?.toString()
        ).firstOrNull { !it.isNullOrBlank() } ?: "(no name)"
        val kind = element?.className?.toString()?.substringAfterLast('.') ?: "Item"
        return Finding(
            result.sourceCheckClass.simpleName,
            "$kind ${name.take(40)}",
            result.getMessage(Locale.ENGLISH).toString().replace('\n', ' ')
                .replace(Regex("[0-9]+"), "#")
        ).also {
            it.bounds = element?.boundsInScreen?.toString().orEmpty()
            element?.boundsInScreen?.let { shown ->
                it.screenBounds = android.graphics.Rect(
                    shown.left,
                    shown.top,
                    shown.right,
                    shown.bottom
                )
            }
        }
    }
}
