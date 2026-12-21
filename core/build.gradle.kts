import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    // The rules of failures of lint-rules hold here too: a failure is passed on with its cause, so
    // that the app can write it to its log.
    alias(libs.plugins.android.lint)
    alias(libs.plugins.kover)
}
kotlin { jvmToolchain(21) }
// Kover counts the lines of this module that the unit tests run. The tests of the device are
// not part of it, so the floor is that of :core:test alone. The floor is the share of the day it
// was set, rounded down to a whole percent. The build fails below it, and .github/limits.json lets
// it only go up.
kover {
    reports {
        verify {
            rule {
                minBound(95, CoverageUnit.LINE, AggregationType.COVERED_PERCENTAGE)
            }
        }
    }
}
lint {
    abortOnError = true
    checkTestSources = false
}
val pitest: Configuration by configurations.creating
dependencies {
    pitest(libs.pitest)
    lintChecks(project(":lint-rules"))
    implementation(libs.okhttp)
    implementation(libs.coroutines.core)
    compileOnly(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.kotest.property)
}
// The tests with generated input run here and on Android, which reads JSON and addresses with code
// of its own (see app/build.gradle.kts).
sourceSets.test {
    kotlin.srcDir("src/brokenInput/kotlin")
    kotlin.srcDir("src/sourceText/kotlin")
    kotlin.srcDir("src/networkFaults/kotlin")
}
tasks.test {
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // The run of the night sets these, and a result of other cases is no result for them.
    inputs.property(
        "generated",
        listOf("GENERATED_SEED", "GENERATED_FACTOR").map { System.getenv(it).orEmpty() }
    )
    // The run of the night cuts every answer at every length, and the result of a run that cuts
    // a few is no result for it.
    inputs.property("faultSweep", System.getenv("FAULT_SWEEP").orEmpty())
}

// Mutation testing: `./gradlew :core:pitest` changes the code in small ways, such as turning a
// comparison round or removing a call, and runs the tests on each change. A change that no test
// notices is a fault that the tests would let through. The share of changes that the tests notice
// is the mutation score, which says how good the tests are, where code coverage says only which
// code they run. The report is in core/build/reports/pitest. The tool runs by itself and not
// through a plugin of Gradle. The plugin that works with Gradle 9 is only on the Gradle plugin
// portal, which refuses runners of the CI at times.
tasks.register<JavaExec>("pitest") {
    group = "verification"
    description = "Changes the code in small ways and checks that the tests notice"
    dependsOn(tasks.testClasses)
    val tested = sourceSets.test.get().runtimeClasspath
    val changed = sourceSets.main.get().output.classesDirs
    val sources = files("src/main/kotlin")
    val report = layout.buildDirectory.dir("reports/pitest")
    inputs.files(tested, changed, sources)
    outputs.dir(report)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = pitest
    mainClass.set("org.pitest.mutationtest.commandline.MutationCoverageReport")
    argumentProviders.add {
        listOf(
            "--classPath" to tested.files.joinToString(","),
            // Only the code of the module is changed, and not its tests.
            "--mutableCodePaths" to changed.files.joinToString(","),
            "--sourceDirs" to sources.asPath,
            "--reportDir" to report.get().asFile.path,
            "--targetClasses" to "io.github.yyan115.opentune.core.*",
            "--targetTests" to "io.github.yyan115.opentune.core.*",
            // The generated tests make thousands of cases, and a run for each change would take
            // hours.
            "--excludedTestClasses" to "io.github.yyan115.opentune.core.Broken*",
            // The share of changes that the tests notice. It was 68% when this check was added and
            // 70% after the tests of the requests of the client, and it may only go up, so the
            // build fails below it.
            "--mutationThreshold" to "71",
            // A change runs in a process of its own, and the changes run side by side, as many as
            // the machine has processors. With two at a time the job took seven of its eight
            // minutes.
            "--threads" to Runtime.getRuntime().availableProcessors().toString(),
            "--outputFormats" to "HTML,XML",
            "--timestampedReports" to "false",
            // Kotlin writes checks of its own into the code, and a change to them is not a fault of
            // ours.
            "--excludedMethods" to "hashCode,equals,toString,copy,component*",
            "--avoidCallsTo" to "kotlin.jvm.internal,kotlin.ranges,kotlin.collections"
        ).map { (name, value) -> "$name=$value" }
    }
}
