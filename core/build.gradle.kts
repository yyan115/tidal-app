import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    // The rules of failures of lint-rules hold here too: a failure is passed on with its cause, so
    // that the app can write it to its log.
    alias(libs.plugins.android.lint)
    alias(libs.plugins.kover)
}
kotlin {
    jvmToolchain(21)
    // A warning of the compiler fails the build, in the code of the module and in its tests. A
    // result that nobody uses is one, for every function of the project and for those of Kotlin. A
    // call that drops its result on purpose is written as "val _ = call()", and a function whose
    // result is an extra is marked @IgnorableReturnValue. Kotlin has a setting of its own for the
    // checker since 2.5.0, and the older version that CodeQL reads knows only this option.
    compilerOptions {
        allWarningsAsErrors = true
        freeCompilerArgs.add("-Xreturn-value-checker=full")
    }
}
// Kover counts the lines of this module that the unit tests run. The tests of the device are
// not part of it, so the floor is that of :core:test alone. The floor is the share of the day it
// was set, rounded down to a whole percent. The build fails below it, and .github/limits.json lets
// it only go up.
kover {
    // Only the classes of the project count, so only they are measured. The agent would otherwise
    // count the lines of the libraries as well, such as those of the reader of JSON, which run for
    // every sign of thousands of made up answers.
    currentProject { instrumentation { includedClasses.add("io.github.yyan115.opentune.*") } }
    reports {
        verify {
            rule {
                minBound(96, CoverageUnit.LINE, AggregationType.COVERED_PERCENTAGE)
            }
        }
    }
}
lint {
    abortOnError = true
    checkTestSources = false
}
val pitest: Configuration = configurations.create("pitest")

// The fuzz tests of the readers have a source set of their own, because they run on the platform of
// JUnit 5 and the other tests of the module run on JUnit 4.
val fuzz = sourceSets.create("fuzz") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
    // The saved inputs lie where the fuzzer writes the inputs that make a test fail.
    resources.srcDir("src/test/resources")
    resources.include("**/Fuzz*Inputs/**")
}
configurations.named("fuzzImplementation") { extendsFrom(configurations.implementation.get()) }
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
    "fuzzImplementation"(libs.json)
    "fuzzImplementation"(libs.jazzer)
    "fuzzRuntimeOnly"(libs.junit.jupiter.engine)
    "fuzzRuntimeOnly"(libs.junit.platform.launcher)
    constraints {
        pitest(libs.commons.lang) {
            because("Commons Text asks for 3.12.0, which has the weakness CVE-2025-48924")
        }
    }
}
// The tests with generated input run here and on Android, which reads JSON and addresses with code
// of its own (see app/build.gradle.kts).
sourceSets.test {
    kotlin.srcDir("src/brokenInput/kotlin")
    kotlin.srcDir("src/sourceText/kotlin")
    kotlin.srcDir("src/networkFaults/kotlin")
    // The runner that runs the tests of a pull request many times, with its class for the unit
    // tests.
    kotlin.srcDir("src/repeat/kotlin")
    kotlin.srcDir("src/repeatUnit/kotlin")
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
    // The tests that the checks of a pull request run many times, and a result of other tests is no
    // result for them.
    inputs.property(
        "repeated",
        listOf("REPEAT_TESTS", "REPEAT_RUNS").map { System.getenv(it).orEmpty() }
    )
    // The run of the night cuts every answer at every length, and the result of a run that cuts
    // a few is no result for it.
    inputs.property("faultSweep", System.getenv("FAULT_SWEEP").orEmpty())
}

// The fuzz tests of the readers (src/fuzz) run in two ways.
// - fuzzRegression reads the inputs that are saved in git, for each test the files of a folder
//   named after it in src/test/resources, which takes seconds. The task test runs it at its end, so
//   every check of a pull request makes it. An input that takes longer than 10 seconds fails.
// - fuzz makes new inputs and steers toward code that no earlier input reached, for the time of
//   -PfuzzDuration, such as 5m for each test. It writes the input that makes a test fail to the
//   folder of that test, where fuzzRegression finds it from then on. Jazzer fuzzes one test in a
//   JVM, so each test has a task of its own, such as fuzzAddressesTidalLink, and each class has a
//   task for its tests, such as fuzzAddresses. Run it with --continue, so that a test that fails
//   does not stop the others.
fun Test.fuzzing() {
    group = "verification"
    testClassesDirs = fuzz.output.classesDirs
    classpath = fuzz.runtimeClasspath
    useJUnitPlatform()
    maxHeapSize = "512m"
    systemProperty("jazzer.instrument", "io.github.yyan115.opentune.core.**,org.json.**")
    jvmArgs("-XX:+EnableDynamicAgentLoading")
}
tasks.register<Test>("fuzzRegression") {
    description = "Reads the saved inputs of the fuzz tests"
    fuzzing()
    systemProperty("junit.jupiter.execution.timeout.default", "10s")
    systemProperty("junit.jupiter.execution.timeout.thread.mode.default", "SEPARATE_THREAD")
}
tasks.test { finalizedBy("fuzzRegression") }

val fuzzTargets = fileTree("src/fuzz/kotlin").matching { include("**/Fuzz*.kt") }.files
    .sortedBy { it.name }.flatMap { source ->
        val text = source.readText()
        val packageName = Regex("""(?m)^package (\S+)""").find(text)!!.groupValues[1]
        val className = source.nameWithoutExtension
        Regex("""@FuzzTest\s+fun\s+(\w+)""").findAll(text).map {
            Triple("$packageName.$className", className.removePrefix("Fuzz"), it.groupValues[1])
        }
    }
val fuzzClasses = fuzzTargets.groupBy({ it.second }, { it })
var fuzzBefore: TaskProvider<Test>? = null
fuzzClasses.forEach { (name, targets) ->
    val ofClass = targets.map { (className, _, method) ->
        val previous = fuzzBefore
        tasks.register<Test>("fuzz$name${method.replaceFirstChar { it.uppercase() }}") {
            description = "Fuzzes $className.$method for the time of -PfuzzDuration"
            fuzzing()
            filter.includeTestsMatching("$className.$method*")
            environment("JAZZER_FUZZ", "1")
            // An input that takes longer than this is a loop that does not end. Jazzer hands the
            // time to the fuzzer, and the mode keeps JUnit from ending the whole run at it.
            systemProperty("junit.jupiter.execution.timeout.default", "10s")
            systemProperty("junit.jupiter.execution.timeout.mode", "disabled")
            providers.gradleProperty("fuzzDuration").orNull?.let {
                systemProperty("jazzer.max_duration", it)
            }
            outputs.upToDateWhen { false }
            outputs.doNotCacheIf("A run of the fuzzer always makes new inputs") { true }
            previous?.let { mustRunAfter(it) }
        }.also { fuzzBefore = it }
    }
    tasks.register("fuzz$name") {
        group = "verification"
        description = "Fuzzes the tests of $name for the time of -PfuzzDuration"
        dependsOn(ofClass)
    }
}
tasks.register("fuzz") {
    group = "verification"
    description = "Fuzzes every reader for the time of -PfuzzDuration"
    dependsOn(fuzzClasses.keys.map { "fuzz$it" })
}

// The coverage tool measures every test task of the module, and its reports run them all. The
// tasks of the fuzzer are no part of the coverage. Without this, the reports of a pull request
// started every fuzz test, each for as long as the fuzzer runs without a set time. The source set
// of the fuzz tests is test code, and the tool would count it as code to cover.
kover {
    currentProject {
        sources {
            excludedSourceSets.add("fuzz")
        }
        instrumentation {
            disabledForTestTasks.addAll(
                tasks.withType<Test>().names.filter { it.startsWith("fuzz") }
            )
        }
    }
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
    // The changes run the tests in processes of their own, which ask no outside server either.
    val closed = tasks.test.get().systemProperties.filterKeys { "roxy" in it || "hosts" in it }
        .map { "-D${it.key}=${it.value}" }.joinToString(",")
    // Each of these processes runs code that it has just loaded and ends soon, so the second
    // compiler of Java and a collector of garbage with threads of its own take more time than
    // they give. The flags change how fast the tests run and not what they do.
    // Without the second compiler Java makes room for 48 MB of compiled code only, so the room
    // is named.
    val quick = "-XX:+UseSerialGC,-XX:TieredStopAtLevel=1,-XX:ReservedCodeCacheSize=256m"
    argumentProviders.add {
        listOf(
            "--classPath" to tested.files.joinToString(","),
            "--jvmArgs" to "$closed,$quick",
            // Only the code of the module is changed, and not its tests.
            "--mutableCodePaths" to changed.files.joinToString(","),
            "--sourceDirs" to sources.asPath,
            "--reportDir" to report.get().asFile.path,
            "--targetClasses" to "io.github.yyan115.opentune.core.*",
            "--targetTests" to "io.github.yyan115.opentune.core.*",
            // The generated tests make thousands of cases, and a run for each change would take
            // hours. The tests of the package faults try every request under every fault of the
            // network and wait for time limits, and a run of them for each change took the job
            // from seven to ten minutes. The checks run them once. A test that is left out here can
            // only lower the score.
            "--excludedTestClasses" to "*.core.Broken*,*.core.faults.*",
            // The share of changes that the tests notice, as the whole percent that the report
            // gives. It was 68% when this check was added, 70% after the tests of the requests of
            // the client and 77% after the tests of the limits of the readers. It may only go up,
            // so the build fails below it.
            "--mutationThreshold" to "77",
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
