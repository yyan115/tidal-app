plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.spotless)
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
// The classpath of the Android unit tests is read as the Android Gradle plugin reads it, by the
// type of its files, because the libraries of Android have more than one form.
subprojects {
    tasks.register("fetchTestLibraries") {
        val names =
            setOf("testRuntimeClasspath", "koverJvmAgent", "koverJvmReporter", "robolectricAndroid")
        val libraries = files(configurations.matching { it.name in names })
        val type = Attribute.of("artifactType", String::class.java)
        val ofAndroid = files(
            provider {
                configurations.matching { it.name == "debugUnitTestRuntimeClasspath" }.map {
                    it.incoming.artifactView {
                        attributes { attribute(type, "android-classes-jar") }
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
