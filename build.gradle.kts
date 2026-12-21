import io.gitlab.arturbosch.detekt.Detekt
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.spotless)
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover) apply false
}

// The format of the Kotlin code is checked with ktlint. "./gradlew spotlessApply" formats the
// files, and "./gradlew spotlessCheck" fails for a file that is not formatted. The rules are in
// .editorconfig.
spotless {
    kotlin {
        target("app/src/**/*.kt", "core/src/**/*.kt", "lint-rules/src/**/*.kt")
        ktlint(libs.versions.ktlint.get())
    }
    kotlinGradle {
        target("*.gradle.kts", "app/*.gradle.kts", "core/*.gradle.kts", "lint-rules/*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
    }
}

// The unit tests run in a job of their own, and the job that builds and lints is the only one that
// saves the Gradle cache. This task fetches the libraries of the unit tests and of the coverage
// report without running a test, so that the cache holds them for the job that runs the tests.
// Only the libraries from outside are fetched. A module of this project on the classpath of a test
// is a file that a build makes, and this task builds nothing. The classpath of the Android unit
// tests is read as the Android Gradle plugin reads it, by the type of its files, because the
// libraries of Android have more than one form.
subprojects {
    tasks.register("fetchTestLibraries") {
        val names =
            setOf("testRuntimeClasspath", "koverJvmAgent", "koverJvmReporter", "robolectricAndroid")
        val type = Attribute.of("artifactType", String::class.java)
        val libraries = files(
            provider {
                configurations.matching { it.name in names }.map {
                    it.incoming.artifactView {
                        componentFilter { part -> part is ModuleComponentIdentifier }
                    }.files
                }
            }
        )
        val ofAndroid = files(
            provider {
                configurations.matching { it.name == "debugUnitTestRuntimeClasspath" }.map {
                    it.incoming.artifactView {
                        attributes { attribute(type, "android-classes-jar") }
                        componentFilter { part -> part is ModuleComponentIdentifier }
                    }.files
                }
            }
        )
        doLast {
            val count = libraries.files.size + ofAndroid.files.size
            logger.lifecycle("$count files of the unit test libraries are fetched.")
        }
    }
}

// The size and the tangle of the code are limited with detekt. Only the rules that measure the
// length of a function and of a class, the number of functions in a file or a class, the branches,
// the nesting, the parameters, the conditions, and the return and throw statements are turned on,
// and every other rule is off, so that a new version of detekt cannot turn on a rule that nobody
// chose. There is no baseline file and no suppression. The thresholds in config/detekt are the
// record: each is the largest value that the code had when it was set, and .github/limits.json
// lists each of them, where it may only go down. "./gradlew detekt detektComposables detektTest"
// runs the three checks.
// A function that is marked @Composable describes a screen with nested calls, so it is five to
// seven times longer than any other function and has as many branches. The checks of the length and
// the branches in the first run leave these functions out, and the second run holds them to limits
// of their own, so that the limits of the other code stay tight. The tests have limits of their own
// as well.
val detektMainSource =
    files("app/src/main", "app/src/debug", "core/src/main", "lint-rules/src/main")
val detektTestSource =
    files(
        "app/src/test",
        "app/src/androidTest",
        "app/src/sharedTest",
        "core/src/test",
        "core/src/brokenInput",
        "core/src/sourceText",
        "core/src/fuzz",
        "core/src/repeat",
        "core/src/repeatUnit",
        "lint-rules/src/test"
    )
detekt {
    config.setFrom("config/detekt/main.yml")
    source.setFrom(detektMainSource)
}
tasks.register<Detekt>("detektComposables") {
    config.setFrom("config/detekt/composables.yml")
    setSource(detektMainSource)
}
tasks.register<Detekt>("detektTest") {
    config.setFrom("config/detekt/tests.yml")
    setSource(detektTestSource)
}
// The findings are printed to the log of the build, so that no report file is written. Only the
// rules of the configuration run.
tasks.withType<Detekt>().configureEach {
    buildUponDefaultConfig = false
    reports {
        html.required = false
        xml.required = false
        txt.required = false
        sarif.required = false
        md.required = false
    }
}

// The distance of the code from each threshold. detektMeasure reads the same files with thresholds
// of 1, so every function and class is a finding with its value, and it never fails.
// scripts/limit_slack.py takes the largest values from the reports in build/detekt-measure. detekt
// does not tell how many return or throw statements a function has, so these two limits are one
// lower than those of the checks, and a finding says that the limit is met.
val detektMeasured = layout.buildDirectory.dir("detekt-measure")
val detektMeasureConfigs = tasks.register<Copy>("detektMeasureConfigs") {
    from("config/detekt")
    into(detektMeasured)
    filter { line ->
        line.replace(Regex("""^(\s+\w*[tT]hreshold\w*: )\d+$""")) { "${it.groupValues[1]}1" }
            .replace(Regex("""^(\s+max: )(\d+)$""")) {
                "${it.groupValues[1]}${it.groupValues[2].toInt() - 1}"
            }
            .replace("maxIssues: 0", "maxIssues: -1\nconsole-reports:\n  active: false")
    }
}
val detektMeasures = listOf(
    Triple("Main", "main.yml", detektMainSource),
    Triple("Composables", "composables.yml", detektMainSource),
    Triple("Tests", "tests.yml", detektTestSource)
).map { (name, file, sources) ->
    tasks.register<Detekt>("detektMeasure$name") {
        dependsOn(detektMeasureConfigs)
        config.setFrom(detektMeasured.map { it.file(file) })
        setSource(sources)
        reports {
            xml.required = true
            xml.outputLocation = detektMeasured.map { it.file("$name.xml") }
            txt.required = true
            txt.outputLocation = detektMeasured.map { it.file("$name.txt") }
        }
    }
}
tasks.register("detektMeasure") { dependsOn(detektMeasures) }
