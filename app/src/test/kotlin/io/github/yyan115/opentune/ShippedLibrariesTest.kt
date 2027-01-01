package io.github.yyan115.opentune

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.LicenceDocuments
import io.github.yyan115.opentune.ui.licenceAsset
import io.github.yyan115.opentune.ui.licenceEntries
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Every library and list that the app ships is named on the page of licences. */
@RunWith(RobolectricTestRunner::class)
class ShippedLibrariesTest {
    /** The component of the list under which each library stands, by the start of its name. */
    private val components = mapOf(
        "androidx." to "Android Jetpack",
        "androidx.media3:" to "Media3",
        "com.google.accompanist:" to "Accompanist",
        "com.google.guava:" to "Guava",
        "com.squareup.okhttp3:" to "OkHttp and Okio",
        "com.squareup.okio:" to "OkHttp and Okio",
        "io.coil-kt.coil3:" to "Coil",
        "org.jetbrains.androidx." to "Android Jetpack",
        "org.jetbrains.compose." to "Android Jetpack",
        "org.jetbrains.kotlin:" to "Kotlin and kotlinx.coroutines",
        "org.jetbrains.kotlinx:kotlinx-coroutines" to "Kotlin and kotlinx.coroutines",
        "org.jetbrains.kotlinx:kotlinx-serialization" to "kotlinx.serialization",
        "org.jetbrains:annotations" to "JetBrains Annotations",
        "org.jspecify:" to "JSpecify"
    )

    @Test fun everyEntryOfTheListOpensTheTextOfItsLicence() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val notices = licenceAsset(app, "THIRD_PARTY_NOTICES.txt")
        val without = licenceEntries(notices, "OpenTune").filterNot { entry ->
            val file = LicenceDocuments[entry.page]
            file != null && licenceAsset(app, file).isNotBlank()
        }
        assertEquals(emptyList<String>(), without.map { it.name })
    }

    // Fixes: Libraries and a list missing from the licences
    // Fixes the kind (rule): Libraries and a list missing from the licences
    @Test fun everyShippedLibraryStandsInTheListOfLicences() {
        val named = File("src/main/assets/licenses/THIRD_PARTY_NOTICES.txt").readLines()
            .filter { it.startsWith("| ") }.map { it.split('|')[1].trim() }.toSet()
        val shipped = File("gradle.lockfile").readLines()
            .filter { "releaseRuntimeClasspath" in it }.map { it.substringBefore('=') }
        val missing = shipped.mapNotNull { library ->
            val component = components.filterKeys(library::startsWith).maxByOrNull { it.key.length }
            library.takeIf { component == null || component.value !in named }
        }
        assertEquals(emptyList<String>(), missing)
        // OkHttp ships the list of public suffixes, which is under a licence of its own.
        assertEquals(true, "Public Suffix List" in named)
    }
}
