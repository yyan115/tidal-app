package io.github.yyan115.opentune

import io.github.yyan115.opentune.KnownFindings.Finding
import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules for the checks that every device test passes: StrictMode on the main thread and in the
 * process, and LeakCanary after each test. They read the build and the sources as text, so a check
 * that is taken out of the build, the runner or a test class fails here.
 */
class DeviceChecksRulesTest {
    private val tests = File("src/androidTest/kotlin/io/github/yyan115/opentune")
    private fun source(name: String) = SourceText.code(File(tests, name).readText())
    private val build = SourceText.code(File("build.gradle.kts").readText())

    private fun assertHolds(text: String, what: String, needle: String) =
        assertTrue("$what must hold: $needle", SourceText.holds(text, needle))

    @Test fun theDeviceTestsRunThroughTheRunnerThatPreparesTheChecks() {
        assertHolds(
            build,
            "build.gradle.kts",
            "testInstrumentationRunner = \"io.github.yyan115.opentune.DeviceTestRunner\""
        )
        val runner = source("DeviceTestRunner.kt")
        assertHolds(runner, "DeviceTestRunner", "System.setProperty(\"android.junit.runner\"")
        assertHolds(runner, "DeviceTestRunner", "CheckedTestRunner::class.java.name")
        assertHolds(runner, "DeviceTestRunner", "StrictChecks.install()")
        assertHolds(runner, "DeviceTestRunner", "AppWatcher.appDefaultWatchers(app).filterNot")
        assertHolds(runner, "DeviceTestRunner", "it is RootViewWatcher")
    }

    @Test fun aLeakThatAndroidCausesIsLeftOutOnlyOnTheVersionsWithTheFault() {
        val runner = source("DeviceTestRunner.kt")
        assertHolds(runner, "DeviceTestRunner", "ServiceBinder")
        assertHolds(runner, "DeviceTestRunner", "SDK_INT < Build.VERSION_CODES.TIRAMISU")
    }

    @Test fun leakCanaryIsADependencyOfTheTestAppOnly() {
        val lines = build.lines().filter { "leakcanary" in it.lowercase() }
        assertTrue("No dependency on LeakCanary in build.gradle.kts", lines.isNotEmpty())
        assertTrue(
            "LeakCanary may only be a dependency of the device tests: $lines",
            lines.all { it.trim().startsWith("androidTestImplementation(") }
        )
        val catalog = File("../gradle/libs.versions.toml").readText()
        assertTrue("leakcanary-android-instrumentation" in catalog)
    }

    @Test fun theAppHasNeitherLeakCanaryNorStrictMode() {
        val shipped = listOf("src/main", "../core/src/main").flatMap { folder ->
            File(folder).walkTopDown().filter { it.extension == "kt" }.toList()
        }
        assertTrue("Only ${shipped.size} files of the app found", shipped.size > 50)
        val found = shipped.filter { file ->
            SourceText.code(file.readText()).let { "leakcanary" in it || "StrictMode" in it }
        }.map { it.name }
        assertEquals(
            "The checks of the device tests are not part of the app",
            emptyList<String>(),
            found
        )
    }

    @Test fun theLeakCanaryScreensAndReceiversAreLeftOutOfTheTestApp() {
        val manifest = SourceText.squeeze(File("src/androidTest/AndroidManifest.xml").readText())
        listOf(
            "leakcanary.internal.LeakCanaryFileProvider",
            "leakcanary.internal.activity.LeakActivity",
            "leakcanary.internal.activity.LeakLauncherActivity",
            "leakcanary.internal.RequestPermissionActivity",
            "leakcanary.internal.NotificationReceiver"
        ).forEach {
            assertTrue(
                "$it stays in the test app",
                Regex("""\"$it\"tools:node=\"remove\"""").containsMatchIn(manifest)
            )
        }
    }

    @Test fun everyTestIsWrappedInTheChecks() {
        assertHolds(
            source("CheckedTestRunner.kt"),
            "CheckedTestRunner",
            "DeviceChecks().apply(super.methodBlock(method)"
        )
        assertHolds(
            source("CheckedParametersRunnerFactory.kt"),
            "CheckedParametersRunnerFactory",
            "DeviceChecks().apply(super.methodBlock(method)"
        )
        val checks = source("DeviceChecks.kt")
        assertHolds(checks, "DeviceChecks", "DetectLeaksAfterTestSuccess(")
        assertHolds(checks, "DeviceChecks", "StrictChecks.take()")
        assertHolds(checks, "DeviceChecks", "KnownFindings.problem(")
    }

    @Test fun everyClassRunsWithARunnerThatHasTheChecks() {
        val files = tests.walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("Only ${files.size} files found", files.size > 100)
        val wrong = files.flatMap { file ->
            val text = SourceText.code(file.readText())
            Regex("""@RunWith\(([^)]*)\)""").findAll(text).mapNotNull { match ->
                val runner = match.groupValues[1].trim()
                when {
                    runner == "AndroidJUnit4::class" -> null

                    runner.endsWith("Parameterized::class") &&
                        "UseParametersRunnerFactory(" in SourceText.squeeze(text) &&
                        "CheckedParametersRunnerFactory::class" in SourceText.squeeze(text) -> null

                    else -> "${file.name}: $runner"
                }
            }.toList()
        }
        assertEquals("These classes run without the checks", emptyList<String>(), wrong)
    }

    @Test fun strictModeWatchesTheMainThreadAndTheWholeProcess() {
        val strict = source("StrictChecks.kt")
        listOf(
            "detectDiskReads()",
            "detectDiskWrites()",
            "detectNetwork()",
            "detectLeakedClosableObjects()",
            "detectLeakedSqlLiteObjects()",
            "setThreadPolicy(",
            "setVmPolicy("
        ).forEach { assertHolds(strict, "StrictChecks", it) }
        // A violation goes to the list and the test fails: a policy that logs or kills the process
        // would not.
        assertTrue("penaltyListener(" in SourceText.squeeze(strict))
        assertTrue("penaltyDeath" !in strict && "penaltyLog" !in strict)
    }

    @Test fun leakDetectionIsSkippedOnlyForTheTestsThatAreNamedHere() {
        // A test that Android makes keep an object is the only reason to skip the check. The list
        // may only shrink.
        val skipped = tests.walkTopDown().filter {
            it.extension == "kt" && "@SkipLeakDetection(" in SourceText.code(it.readText())
        }.map { it.name }.sorted().toList()
        assertEquals(listOf("PlayerUnreachableTest.kt"), skipped)
    }

    @Test fun aViolationThatNobodyKnowsFailsTheTest() {
        val frames = listOf("a.B.read(B.kt:3)", "a.C.run(C.kt:9)")
        val message = KnownFindings.problem(
            "ATest#aTest",
            listOf(Finding("DiskReadViolation", frames))
        )
            ?.message
        assertTrue(message!!.contains("DiskReadViolation") && message.contains(frames.first()))
        assertNull(KnownFindings.problem("ATest#aTest", emptyList()))
    }

    @Test fun aLeakIsNamedByThePlaceThatOpenedIt() {
        val found = Finding(
            "LeakedClosableViolation",
            listOf("dalvik.system.CloseGuard.warnIfOpen(CloseGuard.java:1)"),
            listOf("a.Source.open(Source.kt:3)", "io.github.yyan115.opentune.Run.go(Run.kt:9)")
        )
        assertEquals("io.github.yyan115.opentune.Run.go", found.appFrame)
        val message = KnownFindings.problem("T#t", listOf(found))!!.message!!
        assertTrue(message.contains("a.Source.open") && !message.contains("CloseGuard"))
    }

    @Test fun aKnownFaultAndACauseOfAndroidAreLeftOutOfTheFailure() {
        KnownFaults.all.forEach { fault ->
            fault.kinds.forEach { kind ->
                val found = listOf(Finding(kind, fault.stack))
                assertNull("${fault.frame} is known for $kind", KnownFindings.problem("T#t", found))
            }
        }
        KnownFindings.android.forEach { cause ->
            val found = listOf(Finding(cause.kind, listOf("${cause.frame}(X.kt:1)")))
            assertNull(KnownFindings.problem("T#t", found))
        }
    }

    @Test fun aKnownFaultCoversOnlyItsOwnKindAndFrame() {
        KnownFaults.all.forEach { fault ->
            val kinds = listOf("DiskReadViolation", "DiskWriteViolation", "NetworkViolation")
            val other = Finding(kinds.first { it !in fault.kinds }, fault.stack)
            assertNotNull(KnownFindings.problem("T#t", listOf(other)))
        }
        val elsewhere = Finding("DiskReadViolation", listOf("a.Other.call(Other.java:1)"))
        assertNotNull(KnownFindings.problem("T#t", listOf(elsewhere)))
    }

    @Test fun everyKnownFaultIsStillInTheCodeThatCausesIt() {
        assertTrue("The list of known faults is empty", KnownFaults.all.isNotEmpty())
        KnownFaults.all.forEach { fault ->
            val owner = fault.frame.substringBeforeLast('.').substringBefore('$')
                .substringAfterLast('.')
            val declaration = Regex("""(class|object) $owner\b""")
            val file = listOf("src/main", "src/debug").flatMap { root ->
                File(root).walkTopDown().filter { it.extension == "kt" }.toList()
            }.singleOrNull { declaration.containsMatchIn(it.readText()) }
            assertNotNull("The file of ${fault.frame} is gone: remove the fault", file)
            assertTrue(
                "The line of the fault ${fault.frame} is gone from ${file!!.name}: " +
                    "the fault is fixed, so remove it from KnownFaults.all",
                SourceText.holds(file.readText(), fault.line)
            )
            assertTrue("A fault has a reason: ${fault.frame}", fault.reason.length > 30)
            assertTrue(fault.stack.any { it.substringBefore('(') == fault.frame })
        }
        val frames = KnownFaults.all.map { it.frame }
        assertEquals("Each frame is listed once", frames.distinct(), frames)
    }
}
