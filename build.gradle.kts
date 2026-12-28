import io.gitlab.arturbosch.detekt.Detekt
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

// Locked libraries. Every library and every plugin of the app and of the build has the exact
// version that the lock files name, and Gradle checks each downloaded file against the SHA-256
// checksum in gradle/verification-metadata.xml. A build fails when a library or a version is new, or
// when a file is not the one that was recorded, until the lists are changed on purpose. The lists
// are also the record of what the app contains.
// The lock files are gradle.lockfile in each module and in the root, buildscript-gradle.lockfile in
// each of them for the plugins, and settings-gradle.lockfile. They hold the libraries of the app, of
// the tests and of the tools of the checks. They do not hold ktlint, which Spotless resolves in a
// configuration that Gradle cannot lock, so only its checksums guard it. They do not hold Gradle, the
// Java and Android SDKs or the actions of the workflows either: the wrapper checks the checksum of
// Gradle itself, and the actions are pinned by commit. The sources and the documentation of a library
// are not checked, because only a development environment reads them.
// After a change of a library, a plugin or a version, run
//   scripts/update_locked_libraries.sh
// and commit the lists with the change, after a review of what they gained and lost.
// -PlibraryLocks=off leaves out the lock files and keeps the checksums. It is for the builds whose
// libraries differ from those of the app on purpose: CodeQL, which knows only an older version of
// Kotlin, and the coverage report of the device tests.

buildscript {
    // The plugins are libraries as well. This locks their versions.
    if (providers.gradleProperty("libraryLocks").orNull != "off") {
        dependencyLocking {
            lockAllConfigurations()
            lockMode = LockMode.STRICT
        }
    }
    // The plugins bring some libraries in versions with a known weakness (see the version catalog).
    dependencies {
        constraints { libs.bundles.raised.plugins.get().forEach { classpath(it) } }
    }
}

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

allprojects {
    // Every configuration that Gradle resolves is locked, so that no library enters unnoticed. In the
    // strict mode a configuration that the lock files do not name fails as well.
    if (providers.gradleProperty("libraryLocks").orNull != "off") {
        dependencyLocking {
            lockAllConfigurations()
            lockMode = LockMode.STRICT
        }
    }
    // The configuration of the Android Gradle plugin that holds Lint brings some as well.
    configurations.matching { it.name == "androidLintTool" }.configureEach {
        libs.bundles.raised.lint.get().forEach {
            dependencyConstraints.add(project.dependencies.constraints.create(it))
        }
    }
    // Resolves every configuration of the project that can be resolved on its own, which writes its
    // lock state and records the checksum of each file. The plugins create some configurations only
    // when their task exists, so every task is created first, before a configuration is resolved.
    // A configuration that needs the attributes of a task to choose its variant is resolved by the
    // tasks of the checks.
    tasks.register("resolveAndLockAll") {
        notCompatibleWithConfigurationCache("Resolves the configurations when it runs")
        doFirst {
            require(gradle.startParameter.isWriteDependencyLocks) {
                "$path must run with --write-locks. Use scripts/update_locked_libraries.sh."
            }
        }
        doLast {
            tasks.names.forEach { tasks.getByName(it) }
            configurations.filter { it.isCanBeResolved }.forEach { configuration ->
                try {
                    configuration.resolve()
                } catch (error: org.gradle.api.artifacts.ResolveException) {
                    logger.lifecycle("Not resolved on its own: $path ${configuration.name}")
                }
            }
        }
    }
    // No unit test asks a server outside of this computer. A request to any other address goes to
    // a proxy on a port on which nothing listens, so it fails at once. A name is looked up in one
    // file alone, so no name server is asked either. NoOutsideServerTest of app and of core checks
    // both.
    val testHosts = rootProject.file("config/unit-test-hosts")
    tasks.withType<Test>().configureEach {
        inputs.file(testHosts).withPathSensitivity(PathSensitivity.NONE)
        systemProperty("jdk.net.hosts.file", testHosts.absolutePath)
        for (scheme in listOf("http", "https")) {
            systemProperty("$scheme.proxyHost", "127.0.0.1")
            systemProperty("$scheme.proxyPort", "1")
        }
        // One name for both schemes. The names that end in test and invalid are reserved and have
        // no server, and a test can give one an address of its own.
        systemProperty("http.nonProxyHosts", "localhost|127.*|[::1]|*.test|*.invalid")
    }
}
subprojects {
    if (providers.gradleProperty("libraryLocks").orNull != "off") {
        buildscript.dependencyLocking {
            lockAllConfigurations()
            lockMode = LockMode.STRICT
        }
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
// lists each of them, where it may only go down. The length of a function that draws no screen is
// the one limit that was chosen: 60 lines, which fit on a page. The functions that were longer are
// left out of the check by their names, and scripts/long_functions.tsv holds each to its length.
// "./gradlew detekt detektComposables detektTest" runs the three checks.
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
        "core/src/networkFaults",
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
