// The rules of this project that Android Lint checks in the code of the app on every build, beside
// the checks of Lint itself.
plugins { alias(libs.plugins.kotlin.jvm) }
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
    // Each case starts Lint and the Kotlin compiler again on a few lines, so the code of both runs
    // for seconds only. The second compiler of Java takes longer to optimise it than it then saves:
    // without it the tests take half of the processor time. Java then makes room for 48 MB of
    // compiled code only, which Lint could fill, so the room is named as well.
    jvmArgs("-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=256m")
    inputs.property(
        "repeated",
        listOf("REPEAT_TESTS", "REPEAT_RUNS").map { System.getenv(it).orEmpty() }
    )
}
