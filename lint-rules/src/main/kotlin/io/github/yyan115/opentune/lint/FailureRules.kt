package io.github.yyan115.opentune.lint

import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UBlockExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCatchClause
import org.jetbrains.uast.UDeclarationsExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpressionList
import org.jetbrains.uast.UIfExpression
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UParenthesizedExpression
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.UReturnExpression
import org.jetbrains.uast.USwitchClauseExpressionWithBody
import org.jetbrains.uast.USwitchExpression
import org.jetbrains.uast.UThrowExpression
import org.jetbrains.uast.UTryExpression
import org.jetbrains.uast.UVariable
import org.jetbrains.uast.UYieldExpression
import org.jetbrains.uast.visitor.AbstractUastVisitor

/**
 * A failure that the app catches is written to the debug log or passed on, so that a report of the listener names its cause. A catch that keeps
 * the failure to itself is allowed only with a reason, as `//noinspection SilentCatch: <reason>`. Errors go into the log through the list of faults.
 */
class FailureRules :
    Detector(),
    SourceCodeScanner {
    override fun getApplicableUastTypes(): List<Class<out UElement>> =
        listOf(UCatchClause::class.java, UCallExpression::class.java)

    override fun createUastHandler(context: JavaContext): UElementHandler =
        object : UElementHandler() {
            override fun visitCatchClause(node: UCatchClause) {
                checkCauses(context, node)
                if (handles(node.body) || reasonInside(node)) return
                context.report(
                    SILENT_CATCH,
                    node,
                    context.getLocation(node as UElement),
                    "This catch neither writes the failure to the debug log nor passes it on: log it with `debugLog.fault` or `debugLog.add`, throw it, or give the reason as `//noinspection SilentCatch: <reason>`"
                )
            }

            override fun visitCallExpression(node: UCallExpression) {
                when (nameOf(node)) {
                    "runCatching" -> checkRunCatching(context, node)

                    "add" -> if (inDebugLog(node) &&
                        node.valueArguments.any {
                            it !is org.jetbrains.uast.ULiteralExpression &&
                                it.asSourceString().endsWith("ERROR")
                        }
                    ) {
                        context.report(
                            ERROR_WITHOUT_FAULT,
                            node,
                            context.getLocation(node as UElement),
                            "An error line names its fault: use `debugLog.fault(Fault.X, …)`"
                        )
                    }
                }
            }
        }

    /**
     * A `runCatching` is handled when its chain throws the failure again, or logs or throws it in `onFailure`, `getOrElse`, `recover` or in the
     * failure branch of `fold`.
     */
    private fun checkRunCatching(context: JavaContext, call: UCallExpression) {
        var element: UElement = call
        while (true) {
            // Parentheses around a part of the chain are steps of the tree of their own, and are passed over.
            val parent =
                org.jetbrains.uast.skipParenthesizedExprUp(
                    element.uastParent
                ) as? UQualifiedReferenceExpression
                    ?: break
            val selector =
                parent.selector.let {
                    if (it is UParenthesizedExpression) it.expression else it
                } as? UCallExpression
                    ?: break
            // The call stands behind the name of its package, as in kotlin.runCatching { }. Its chain goes on after that.
            if (selector.sourcePsi == call.sourcePsi) {
                element = parent
                continue
            }
            when (nameOf(selector)) {
                "getOrThrow" -> return

                "onFailure", "getOrElse", "recover" -> if (selector.valueArguments.any {
                        handles(it)
                    }
                ) {
                    return
                }

                "fold" -> if (selector.valueArguments.drop(1).any { handles(it) }) return
            }
            element = parent
        }
        context.report(
            SILENT_RUN_CATCHING,
            call,
            context.getLocation(call as UElement),
            "The failure of this `runCatching` goes nowhere: handle it in `.onFailure { }` with `debugLog.fault` or `debugLog.add`, or give the reason as `//noinspection SilentRunCatching: <reason>`"
        )
    }

    /**
     * A catch that throws a new exception in place of the one it caught passes the caught one on as the cause, so that the log keeps what failed
     * underneath, such as the answer of a server behind a message for the listener.
     */
    private fun checkCauses(context: JavaContext, node: UCatchClause) {
        val caught = node.parameters.firstOrNull()?.name?.takeIf { it.isNotBlank() && it != "_" }
        node.body.accept(object : AbstractUastVisitor() {
            override fun visitThrowExpression(node: UThrowExpression): Boolean {
                // A class named with its package, such as test.Unreadable(…), is a call behind a qualified name.
                val thrown = node.thrownExpression.let {
                    if (it is UParenthesizedExpression) it.expression else it
                }
                    .let { if (it is UQualifiedReferenceExpression) it.selector else it }
                val made =
                    thrown is UCallExpression &&
                        (
                            thrown.resolve()?.isConstructor == true ||
                                nameOf(thrown)?.firstOrNull()?.isUpperCase() == true
                            )
                val passed =
                    caught != null &&
                        Regex(
                            """\b${Regex.escape(caught)}\b"""
                        ).containsMatchIn(thrown.sourcePsi?.text.orEmpty())
                if (made && !passed &&
                    !reasonBefore(node)
                ) {
                    context.report(
                        LOST_CAUSE,
                        node,
                        context.getLocation(node as UElement),
                        "This throw replaces the caught failure without it: pass it on as the cause, or give the reason as `//noinspection LostCause: <reason>`"
                    )
                }
                return false
            }
        })
    }

    /** The reason of an exception to the cause rule stands in the line before the throw. */
    private fun reasonBefore(node: UThrowExpression): Boolean {
        val text = node.sourcePsi?.containingFile?.text ?: return false
        val start = node.sourcePsi?.textRange?.startOffset ?: return false
        val lineStart = text.lastIndexOf('\n', start - 1)
        val previous = text.substring(
            text.lastIndexOf('\n', (lineStart - 1).coerceAtLeast(0)) + 1,
            lineStart.coerceAtLeast(0)
        )
        val sameLine = text.substring(lineStart + 1, start)
        return Regex("""//noinspection ${LOST_CAUSE.id}:""").let {
            it.containsMatchIn(previous) ||
                it.containsMatchIn(sameLine)
        }
    }

    /** A catch may also give its reason as the first line of its body, where a catch that follows `}` on the same line has room for it. */
    private fun reasonInside(node: UCatchClause): Boolean = Regex(
        """^\{\s*//noinspection ${SILENT_CATCH.id}:"""
    ).containsMatchIn(node.body.sourcePsi?.text.orEmpty())

    /** The name of the called function, also where Lint cannot resolve the call. */
    private fun nameOf(call: UCallExpression): String? =
        call.methodName ?: call.methodIdentifier?.name

    /**
     * Whether [call] is a call of the debug log. The call is resolved where Lint can resolve it. A log that is made lazily can leave its type
     * unknown to Lint, so a call of `add`, `fault` or `crash` on a receiver named `debugLog` counts as well.
     */
    private fun inDebugLog(call: UCallExpression): Boolean {
        if (call.resolve()?.containingClass?.qualifiedName == DEBUG_LOG ||
            call.receiverType?.canonicalText == DEBUG_LOG
        ) {
            return true
        }
        val receiver = call.receiver?.asSourceString()?.filterNot(
            Char::isWhitespace
        )?.substringAfterLast('.')?.removeSuffix("()")
        return nameOf(call) in LOG_CALLS && receiver == "debugLog"
    }

    private fun writesLog(call: UCallExpression): Boolean =
        inDebugLog(call) || call.resolve()?.hasAnnotation(WRITES_LOG) == true

    /**
     * Whether [element] throws, or writes to the debug log, directly or through a function marked as one that writes it, on every path. A throw or
     * a log line under a condition counts only when each branch of the condition has one, so `if (error is CancellationException) throw error`
     * alone leaves every other failure silent.
     */
    private fun handles(element: UElement?): Boolean = when (element) {
        null -> false

        is UThrowExpression -> true

        is UCallExpression -> writesLog(element) || element.valueArguments.any(::handles)

        is UBlockExpression -> element.expressions.any(::handles)

        is ULambdaExpression -> handles(element.body)

        is UParenthesizedExpression -> handles(element.expression)

        is UReturnExpression -> handles(element.returnExpression)

        is UDeclarationsExpression -> element.declarations.any {
            handles((it as? UVariable)?.uastInitializer)
        }

        is UQualifiedReferenceExpression -> handles(element.receiver) || handles(element.selector)

        is UIfExpression -> handles(element.condition) ||
            (handles(element.thenExpression) && handles(element.elseExpression))

        // A `when` covers every case only with an `else` branch, which has no case values.
        is USwitchExpression -> handles(element.expression) ||
            element.body.expressions.let { clauses ->
                clauses.any {
                    (it as? USwitchClauseExpressionWithBody)?.caseValues?.isEmpty() == true
                } &&
                    clauses.all { clause ->
                        handles((clause as? USwitchClauseExpressionWithBody)?.body)
                    }
            }

        is UTryExpression -> handles(element.tryClause) || handles(element.finallyClause)

        is UExpressionList -> element.expressions.any(::handles)

        // The value of a branch of `when` stands inside a yield.
        is UYieldExpression -> handles(element.expression)

        is UBinaryExpression -> handles(element.leftOperand) || handles(element.rightOperand)

        else -> false
    }

    companion object {
        private const val DEBUG_LOG = "io.github.yyan115.opentune.data.DebugLog"
        private const val WRITES_LOG = "io.github.yyan115.opentune.data.WritesLog"
        private val LOG_CALLS = setOf("add", "fault", "crash")
        private val IMPLEMENTATION = Implementation(FailureRules::class.java, Scope.JAVA_FILE_SCOPE)

        val SILENT_CATCH = Issue.create(
            "SilentCatch",
            "A caught failure that goes nowhere",
            "A failure that is caught and neither logged nor passed on leaves no trace, so a report of a listener cannot name its cause.",
            Category.CORRECTNESS,
            8,
            Severity.ERROR,
            IMPLEMENTATION
        )
        val SILENT_RUN_CATCHING = Issue.create(
            "SilentRunCatching",
            "A `runCatching` whose failure goes nowhere",
            "The failure of a `runCatching` that is neither logged nor passed on leaves no trace, so a report of a listener cannot name its cause.",
            Category.CORRECTNESS,
            8,
            Severity.ERROR,
            IMPLEMENTATION
        )
        val ERROR_WITHOUT_FAULT = Issue.create(
            "ErrorWithoutFault",
            "An error line outside the list of faults",
            "Every error of the debug log is one of the faults of `Fault`, so that each has its test and its text stays the same.",
            Category.CORRECTNESS,
            8,
            Severity.ERROR,
            IMPLEMENTATION
        )
        val LOST_CAUSE = Issue.create(
            "LostCause",
            "A new exception thrown in place of a caught one without it",
            "An exception thrown in a catch in place of the one caught keeps that one as its cause. Without it, the log shows only the new message and not what failed underneath.",
            Category.CORRECTNESS,
            8,
            Severity.ERROR,
            IMPLEMENTATION
        )
    }
}
