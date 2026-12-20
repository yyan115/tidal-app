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
