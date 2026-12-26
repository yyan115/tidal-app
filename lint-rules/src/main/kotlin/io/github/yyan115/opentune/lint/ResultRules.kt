package io.github.yyan115.opentune.lint

import com.android.tools.lint.checks.CheckResultDetector
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiMethod
import org.jetbrains.uast.UBlockExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.UReturnExpression
import org.jetbrains.uast.skipParenthesizedExprDown
import org.jetbrains.uast.skipParenthesizedExprUp

/**
 * Some functions of Java and of Android say only with their result that they did not do their work:
 * a file that is still there, a row that was not stored, a wait that ran out of time. The compiler
 * fails the build for a result that nobody uses, but only for functions that are written in Kotlin
 * and marked for it, so this rule covers [Reports] of the others. A call that drops the result on
 * purpose is written as `val _ = file.delete()`.
 */
class ResultRules :
    Detector(),
    SourceCodeScanner {
    override fun getApplicableMethodNames(): List<String> = REPORTS.flatMap { it.names }.distinct()

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val report = REPORTS.firstOrNull {
            method.name in it.names && method.parameterList.parametersCount >= it.parameters &&
                context.evaluator.isMemberInSubClassOf(method, it.owner, false)
        } ?: return
        if (!dropped(node)) return
        context.report(
            DROPPED_RESULT,
            node,
            context.getLocation(node as UElement),
            "The result of `${method.name}` is dropped, and ${report.says}. Act on it, or write `val _ = ` before the call when the result does not matter"
        )
    }

    /**
     * Whether nothing uses the value of [call]. The last value of a block such as `use { }` is the
     * value of the call of `use`, so it is dropped when that one is.
     */
    private fun dropped(call: UCallExpression): Boolean {
        var value: UCallExpression = call
        while (true) {
            if (CheckResultDetector.isExpressionValueUnused(value)) return true
            value = passedOnBy(value) ?: return false
        }
    }

    /** [expression] without the parentheses around it. */
    private fun inside(expression: UExpression): UExpression =
        expression.skipParenthesizedExprDown()

    /** The chain that [call] ends, such as a?.b()?.delete(), which has the value of the call. */
    private fun chainOf(call: UCallExpression): UExpression {
        var chain: UExpression = call
        while (true) {
            val parent = skipParenthesizedExprUp(chain.uastParent) as? UQualifiedReferenceExpression
            if (parent == null || inside(parent.selector) != chain) return chain
            chain = parent
        }
    }

    /** The call that gives the value of [call] on as its own, or null. */
    private fun passedOnBy(call: UCallExpression): UCallExpression? {
        val chain = chainOf(call)
        val parent = skipParenthesizedExprUp(chain.uastParent)
        // runCatching { } is over with its last step, such as onFailure { }.
        if (parent is UQualifiedReferenceExpression) {
            return (inside(parent.selector) as? UCallExpression)?.takeIf { it.methodName in STEPS }
        }
        val end = if (parent is UReturnExpression) parent.uastParent else parent
        val block = end as? UBlockExpression ?: return null
        val last = block.expressions.lastOrNull() ?: return null
        if (inside(last) != chain && last != parent) return null
        val lambda = block.uastParent as? ULambdaExpression
        return (lambda?.uastParent as? UCallExpression)?.takeIf { it.methodName in BLOCKS }
    }

    /**
     * The functions [names] of the class [owner] with at least [parameters] parameters. [says] is
     * what the result alone tells.
     */
    class Reports(
        val owner: String,
        val names: List<String>,
        val says: String,
        val parameters: Int = 0
    )

    companion object {
        private const val STILL_THERE = "false means that the file is as it was"
        private const val TOO_LATE = "it alone says that the time ran out"

        /**
         * The functions whose result is the only report of a failure. `File.mkdirs` is not one of
         * them: it says false for a folder that is there already, and a write into a folder that
         * is missing throws.
         */
        val REPORTS = listOf(
            Reports(
                "java.io.File",
                listOf(
                    "delete",
                    "renameTo",
                    "setLastModified",
                    "setReadOnly",
                    "setReadable",
                    "setWritable",
                    "setExecutable"
                ),
                STILL_THERE
            ),
            Reports("kotlin.io.FilesKt__UtilsKt", listOf("deleteRecursively"), STILL_THERE),
            Reports("kotlin.io.FilesKt", listOf("deleteRecursively"), STILL_THERE),
            Reports(
                "java.io.InputStream",
                listOf("read", "skip"),
                "it alone says how many bytes arrived",
                parameters = 1
            ),
            Reports(
                "android.database.sqlite.SQLiteDatabase",
                listOf("insert", "replace"),
                "-1 means that nothing was stored, where insertOrThrow and replaceOrThrow throw"
            ),
            Reports(
                "android.provider.DocumentsContract",
                listOf(
                    "deleteDocument",
                    "removeDocument",
                    "renameDocument",
                    "moveDocument",
                    "copyDocument",
                    "createDocument"
                ),
                "false or null means that the document is as it was"
            ),
            Reports(
                "android.content.ContentResolver",
                listOf("insert", "update", "delete"),
                "null or 0 means that nothing was changed"
            ),
            Reports(
                "android.content.SharedPreferences.Editor",
                listOf("commit"),
                "false means that nothing was stored"
            ),
            Reports(
                "android.graphics.Bitmap",
                listOf("compress"),
                "false means that the picture is not whole"
            ),
            Reports("java.util.concurrent.CountDownLatch", listOf("await"), TOO_LATE, 1),
            Reports("java.util.concurrent.Semaphore", listOf("tryAcquire"), TOO_LATE),
            Reports("java.util.concurrent.locks.Lock", listOf("tryLock"), TOO_LATE),
            Reports("java.util.concurrent.ExecutorService", listOf("awaitTermination"), TOO_LATE),
            Reports("java.lang.Process", listOf("waitFor"), TOO_LATE, 1),
            Reports("kotlinx.coroutines.TimeoutKt", listOf("withTimeoutOrNull"), TOO_LATE),
            Reports(
                "kotlinx.coroutines.BuildersKt__Builders_commonKt",
                listOf("async"),
                "a failure of the work is thrown only where the result is awaited"
            ),
            Reports(
                "kotlinx.coroutines.BuildersKt",
                listOf("async"),
                "a failure of the work is thrown only where the result is awaited"
            )
        )

        /** The functions that give the last value of their block on. */
        private val BLOCKS = setOf(
            "let",
            "run",
            "with",
            "use",
            "runCatching",
            "synchronized",
            "withContext",
            "withLock",
            "runBlocking",
            "coroutineScope"
        )

        /** The steps after `runCatching` that give its value on. */
        private val STEPS = setOf("onFailure", "onSuccess")

        val DROPPED_RESULT = Issue.create(
            "DroppedResult",
            "A dropped result that alone reports a failure",
            "Some functions of Java and of Android throw nothing when they fail and say it only with their result. A result that is dropped hides the failure from the app, from the listener and from the debug log.",
            Category.CORRECTNESS,
            8,
            Severity.ERROR,
            Implementation(ResultRules::class.java, Scope.JAVA_FILE_SCOPE)
        )
    }
}
