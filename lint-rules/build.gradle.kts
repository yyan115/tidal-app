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
}
tasks.jar { manifest { attributes("Lint-Registry-v2" to "io.github.yyan115.opentune.lint.Rules") } }
