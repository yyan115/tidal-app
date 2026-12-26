// The rules of this project that Android Lint checks in the code of the app on every build, beside
// the checks of Lint itself.
plugins { alias(libs.plugins.kotlin.jvm) }
kotlin {
    jvmToolchain(21)
    // A warning of the compiler fails the build, in the code of the module and in its tests.
    compilerOptions { allWarningsAsErrors = true }
}
dependencies {
    compileOnly(libs.lint.api)
    compileOnly(libs.lint.checks)
    testImplementation(libs.lint.api)
    testImplementation(libs.lint.checks)
    testImplementation(libs.lint.tests)
    testImplementation(libs.junit)
    // Lint brings some libraries in versions with a known weakness.
    constraints {
        libs.bundles.raised.lint.get().forEach {
            compileOnly(it)
            testImplementation(it)
        }
    }
}
tasks.jar { manifest { attributes("Lint-Registry-v2" to "io.github.yyan115.opentune.lint.Rules") } }
// The runner that runs the tests of a pull request many times, and its class for the unit tests.
sourceSets.test {
    kotlin.srcDir("../core/src/repeat/kotlin")
    kotlin.srcDir("../core/src/repeatUnit/kotlin")
}
tasks.test {
    inputs.property(
        "repeated",
        listOf("REPEAT_TESTS", "REPEAT_RUNS").map { System.getenv(it).orEmpty() }
    )
}
