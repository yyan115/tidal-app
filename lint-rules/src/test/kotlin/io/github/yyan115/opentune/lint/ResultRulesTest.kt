package io.github.yyan115.opentune.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

/** The rule of dropped results, checked on a call of every function that it covers. */
class ResultRulesTest : LintDetectorTest() {
    override fun getDetector(): Detector = ResultRules()
    override fun getIssues(): List<Issue> = listOf(ResultRules.DROPPED_RESULT)

    /** The classes of Android and of the coroutines, with the functions that the rule covers. */
    private val stubs: Array<TestFile> = arrayOf(
        java(
            """
            package android.database.sqlite;
            public class SQLiteDatabase {
                public long insert(String table, String hack, Object values) { return 0; }
                public long insertOrThrow(String table, String hack, Object values) { return 0; }
                public long replace(String table, String hack, Object values) { return 0; }
            }
            """
        ).indented(),
        java(
            """
            package android.provider;
            public final class DocumentsContract {
                public static boolean deleteDocument(Object resolver, String uri) { return true; }
                public static boolean removeDocument(Object resolver, String uri) { return true; }
                public static String renameDocument(Object resolver, String uri) { return uri; }
                public static String moveDocument(Object resolver, String uri) { return uri; }
                public static String copyDocument(Object resolver, String uri) { return uri; }
                public static String createDocument(Object resolver, String uri) { return uri; }
            }
            """
        ).indented(),
        java(
            """
            package android.content;
            public abstract class ContentResolver {
                public final String insert(String uri) { return uri; }
                public final int update(String uri) { return 1; }
                public final int delete(String uri) { return 1; }
            }
            """
        ).indented(),
        java(
            """
            package android.content;
            public interface SharedPreferences {
                interface Editor { boolean commit(); void apply(); }
            }
            """
        ).indented(),
        java(
            """
            package android.graphics;
            public final class Bitmap {
                public boolean compress(java.io.OutputStream stream) { return true; }
            }
            """
        ).indented(),
        kotlin(
            """
            @file:JvmName("BuildersKt")
            package kotlinx.coroutines
            interface CoroutineScope
            class Deferred<T>
            class Job
            fun <T> CoroutineScope.async(work: () -> T): Deferred<T> = Deferred()
            fun CoroutineScope.launch(work: () -> Unit): Job = Job()
            """
        ).indented(),
        kotlin(
            """
            @file:JvmName("TimeoutKt")
            package kotlinx.coroutines
            fun <T> withTimeoutOrNull(millis: Long, work: () -> T): T? = work()
            """
        ).indented()
    )

    /** What the calls are made on, and a call of each function that the rule covers. */
    private val given = """
        file: java.io.File, bytes: ByteArray, input: java.io.FileInputStream,
        database: android.database.sqlite.SQLiteDatabase, resolver: android.content.ContentResolver,
        editor: android.content.SharedPreferences.Editor, picture: android.graphics.Bitmap,
        latch: java.util.concurrent.CountDownLatch, permits: java.util.concurrent.Semaphore,
        lock: java.util.concurrent.locks.ReentrantLock, process: Process,
        executor: java.util.concurrent.ThreadPoolExecutor,
        scope: kotlinx.coroutines.CoroutineScope
    """.trim()
    private val second = "java.util.concurrent.TimeUnit.SECONDS"
    private val documents = "android.provider.DocumentsContract"
    private val calls = listOf(
        "file.delete()",
        "file.renameTo(file)",
        "file.setLastModified(1L)",
        "file.setReadOnly()",
        "file.setReadable(true)",
        "file.setWritable(true)",
        "file.setExecutable(true)",
        "file.deleteRecursively()",
        "input.read(bytes)",
        "input.skip(4L)",
        """database.insert("plays", null, bytes)""",
        """database.replace("plays", null, bytes)""",
        """$documents.deleteDocument(resolver, "a")""",
        """$documents.removeDocument(resolver, "a")""",
        """$documents.renameDocument(resolver, "a")""",
        """$documents.moveDocument(resolver, "a")""",
        """$documents.copyDocument(resolver, "a")""",
        """$documents.createDocument(resolver, "a")""",
        """resolver.insert("a")""",
        """resolver.update("a")""",
        """resolver.delete("a")""",
        "editor.commit()",
        "picture.compress(java.io.ByteArrayOutputStream())",
        "latch.await(1L, $second)",
        "permits.tryAcquire()",
        "lock.tryLock()",
        "executor.awaitTermination(1L, $second)",
        "process.waitFor(1L, $second)",
        "kotlinx.coroutines.withTimeoutOrNull(1L) { file.length() }",
        "scope.async { file.length() }"
    )

    private fun check(statements: List<String>) = lint().files(
        kotlin(
            (
                listOf("package test", "import kotlinx.coroutines.*", "fun work($given) {") +
                    statements.map { "    $it" } + "}"
                ).joinToString("\n")
        ),
        *stubs
    ).allowMissingSdk().run()

    fun testEveryFunctionOfTheRuleHasACall() {
        val named = ResultRules.REPORTS.flatMap { it.names }.toSet()
        val called = calls.map {
            it.substringBefore('(').substringBefore(" {").substringAfterLast('.')
        }
        assertEquals(named, called.toSet())
    }

    fun testEveryDroppedResultIsAnError() {
        check(calls).expectErrorCount(calls.size)
    }

    fun testAResultThatIsDroppedOnPurposeIsAllowed() {
        check(calls.map { "val _ = $it" }).expectClean()
    }

    fun testAResultThatIsUsedIsAllowed() {
        check(calls.mapIndexed { place, call -> "val answer$place = $call" }).expectClean()
        check(
            listOf(
                "if (!file.delete()) error(\"still there\")",
                "check(file.renameTo(file))",
                "val gone = file.exists().let { file.delete() }",
                "val read = input.use { it.read(bytes) }",
                "val done = runCatching { file.delete() }.getOrThrow()"
            )
        ).expectClean()
    }

    fun testAResultThatABlockGivesOnIsDroppedWithTheResultOfTheBlock() {
        val dropped = listOf(
            "file.let { it.delete() }",
            "file.takeIf { it.exists() }?.delete()",
            "file.parentFile?.let { it.delete() }",
            "input.use { it.read(bytes) }",
            "synchronized(file) { file.delete() }",
            "runCatching { file.delete() }",
            "runCatching { file.delete() }.onFailure { error(it) }",
            "file.apply { delete() }",
            "file.also { it.delete() }",
            "listOf(file).forEach { it.delete() }",
            "if (file.exists()) file.delete()",
            "scope.launch { file.delete() }"
        )
        dropped.forEach { check(listOf("val _ = 1", it)).expectErrorCount(1) }
    }

    fun testACallThatHasAnotherReportOfItsFailureIsAllowed() {
        check(
            listOf(
                "file.mkdirs()",
                "input.read()",
                "database.insertOrThrow(\"plays\", null, bytes)",
                "editor.apply()",
                "latch.await()",
                "process.waitFor()"
            )
        ).expectClean()
    }
}
