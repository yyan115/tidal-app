package io.github.yyan115.opentune.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

/** The rules of failures, each checked on code that breaks it and on code that keeps it. */
class FailureRulesTest : LintDetectorTest() {
    override fun getDetector(): Detector = FailureRules()
    override fun getIssues(): List<Issue> = listOf(
        FailureRules.SILENT_CATCH,
        FailureRules.SILENT_RUN_CATCHING,
        FailureRules.ERROR_WITHOUT_FAULT,
        FailureRules.LOST_CAUSE
    )

    private val log: TestFile = kotlin(
        """
        package io.github.yyan115.opentune.data
        enum class Fault { DOWNLOAD_FAILED }
        annotation class WritesLog
        class DebugLog {
            enum class Category { APP, ERROR }
            fun add(category: Category, text: String) {}
            fun fault(fault: Fault, detail: String? = null, cause: Throwable? = null) {}
        }
    """
    ).indented()

    private fun check(code: String) =
        lint().files(log, kotlin(code).indented()).allowMissingSdk().run()

    fun testANewExceptionWithoutTheCaughtOneIsAnError() {
        check(
            """
        package test
        class Unreadable(message: String, cause: Throwable? = null) : Exception(message, cause)
        fun read(): Int = try { error("x") } catch (failure: IllegalStateException) { throw Unreadable("The answer is unreadable.") }
    """
        ).expectErrorCount(1)
    }

    fun testANewExceptionThatKeepsTheCaughtOneIsAllowed() {
        check(
            """
        package test
        class Unreadable(message: String, cause: Throwable? = null) : Exception(message, cause)
        fun read(): Int = try { error("x") } catch (failure: IllegalStateException) { throw Unreadable("The answer is unreadable.", failure) }
    """
        ).expectClean()
    }

    fun testAnUnnamedCatchThatThrowsANewExceptionIsAnError() {
        check(
            """
        package test
        class Unreadable(message: String) : Exception(message)
        fun read(): Int = try { error("x") } catch (_: IllegalStateException) { throw Unreadable("The answer is unreadable.") }
    """
        ).expectErrorCount(1)
    }

    fun testThrowingTheCaughtExceptionAgainIsAllowed() {
        check(
            """
        package test
        fun read(): Int = try { error("x") } catch (failure: IllegalStateException) { if (failure.message == null) throw failure; 0 }
    """
        ).expectErrorCount(1)
    }

    fun testANewExceptionWithAReasonIsAllowed() {
        check(
            """
        package test
        class Stopped : Exception()
        fun read(): Int = try { error("x") } catch (failure: IllegalStateException) {
            //noinspection LostCause: a stop of the listener is no failure, and its cause says nothing
            throw Stopped()
        }
    """
        ).expectClean()
    }

    fun testACatchThatLogsIsAllowed() {
        check(
            """
        package test
        import io.github.yyan115.opentune.data.*
        fun read(log: DebugLog) { try { error("x") } catch (failure: Exception) { log.fault(Fault.DOWNLOAD_FAILED, null, failure) } }
    """
        ).expectClean()
    }

    fun testACatchThatLogsThroughALazyLogOfTheAppIsAllowed() {
        check(
            """
        package test
        import io.github.yyan115.opentune.data.*
        class App { val debugLog by lazy { DebugLog() } }
        fun read(app: App): List<String> = try { error("x") } catch (error: java.io.IOException) {
            app.debugLog.fault(io.github.yyan115.opentune.data.Fault.DOWNLOAD_FAILED, "x", error); emptyList()
        }
    """
        ).expectClean()
    }

    fun testACatchThatThrowsOnlyUnderAConditionIsAnError() {
        check(
            """
        package test
        fun read(): Int = try { error("x") } catch (error: Exception) {
            if (error is kotlin.coroutines.cancellation.CancellationException) throw error
            0
        }
    """
        ).expectErrorCount(1)
    }

    fun testACatchThatLogsInEveryBranchIsAllowed() {
        check(
            """
        package test
        import io.github.yyan115.opentune.data.*
        fun read(log: DebugLog): Int = try { error("x") } catch (error: Exception) {
            if (error is IllegalStateException) throw error else log.fault(Fault.DOWNLOAD_FAILED, "x", error)
            0
        }
    """
        ).expectClean()
    }

    fun testACatchWithItsReasonAtTheStartOfItsBodyIsAllowed() {
        check(
            """
        package test
        fun read(): String? = try { error("x") } catch (_: Exception) {
            //noinspection SilentCatch: a missing value means no link, and the caller logs that
            null
        }
    """
        ).expectClean()
    }

    fun testACatchWithItsReasonFurtherDownIsAnError() {
        check(
            """
        package test
        fun read(): String? = try { error("x") } catch (_: Exception) {
            val x = 1
            //noinspection SilentCatch: a missing value means no link, and the caller logs that
            null
        }
    """
        ).expectErrorCount(1)
    }

    fun testACatchThatThrowsIsAllowed() {
        check(
            """
        package test
        fun read() { try { error("x") } catch (failure: IllegalStateException) { throw java.io.IOException("unreadable", failure) } }
    """
        ).expectClean()
    }

    fun testACatchThatCallsAFunctionThatWritesTheLogIsAllowed() {
        check(
            """
        package test
        import io.github.yyan115.opentune.data.*
        @WritesLog fun note(text: String) {}
        fun read() { try { error("x") } catch (failure: Exception) { note("unreadable") } }
    """
        ).expectClean()
    }

    fun testASilentCatchIsAnError() {
        check(
            """
        package test
        fun read(): String? = try { error("x") } catch (_: Exception) { null }
    """
        ).expectErrorCount(1)
    }

    fun testARunCatchingThatLogsInGetOrElseIsAllowed() {
        check(
            """
        package test
        import io.github.yyan115.opentune.data.*
        fun read(log: DebugLog): Int = runCatching { error("x") }.getOrElse {
            if (it is IllegalStateException) throw it
            log.fault(Fault.DOWNLOAD_FAILED, "x", it); 0
        }
    """
        ).expectClean()
    }

    fun testARunCatchingWithASilentGetOrElseIsAnError() {
        check(
            """
        package test
        fun read(): Int = runCatching { error("x") }.getOrElse { 0 }
    """
        ).expectErrorCount(1)
    }

    fun testACatchThatOnlyTellsTheListenerIsAnError() {
        check(
            """
        package test
        fun notify(text: String) {}
        fun read() { try { error("x") } catch (failure: Exception) { notify(failure.message.orEmpty()) } }
    """
        ).expectErrorCount(1)
    }

    fun testASilentCatchWithAReasonIsAllowed() {
        check(
            """
        package test
        fun read(): String? = try { error("x") }
        //noinspection SilentCatch: a missing value means no link, and the caller logs that
        catch (_: Exception) { null }
    """
        ).expectClean()
    }

    fun testARunCatchingThatLogsItsFailureIsAllowed() {
        check(
            """
        package test
        import io.github.yyan115.opentune.data.*
        fun read(log: DebugLog) = runCatching { error("x") }.onFailure { log.add(DebugLog.Category.APP, "unreadable") }.getOrNull()
    """
        ).expectClean()
    }

    fun testARunCatchingThatThrowsItsFailureIsAllowed() {
        check(
            """
        package test
        fun read() = runCatching { error("x") }.getOrThrow()
    """
        ).expectClean()
    }

    fun testARunCatchingWhoseFailureGoesNowhereIsAnError() {
        check(
            """
        package test
        fun read() = runCatching { error("x") }.getOrNull()
    """
        ).expectErrorCount(1)
    }

    fun testAnErrorLineOutsideTheFaultsIsAnError() {
        check(
            """
        package test
        import io.github.yyan115.opentune.data.*
        fun read(log: DebugLog) { log.add(DebugLog.Category.ERROR, "something broke") }
    """
        ).expectErrorCount(1)
    }
}
