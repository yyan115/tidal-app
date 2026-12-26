package io.github.yyan115.opentune.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API
import com.android.tools.lint.detector.api.Issue

/** The rules of this project that Lint checks. */
class Rules : IssueRegistry() {
    override val issues: List<Issue> = listOf(
        FailureRules.SILENT_CATCH,
        FailureRules.SILENT_RUN_CATCHING,
        FailureRules.ERROR_WITHOUT_FAULT,
        FailureRules.LOST_CAUSE,
        ResultRules.DROPPED_RESULT
    )
    override val api: Int = CURRENT_API
    override val minApi: Int = 12
    override val vendor = Vendor(vendorName = "OpenTune", identifier = "opentune-rules")
}
