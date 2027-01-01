package io.github.yyan115.opentune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.TrackListTitle
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Every count of the app follows the rules of English, as all of its texts are English. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CountRulesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    // Fixes the kind (rule): Counts read wrong on phones in other languages
    @Test fun noCountIsAskedForByTheRulesOfThePhonesLanguage() {
        val asks = Regex("""pluralStringResource\(|getQuantityString\(|getQuantityText\(""")
        val found = File("src/main/kotlin").walkTopDown()
            .filter { it.extension == "kt" && it.name != "Counts.kt" }
            .flatMap { file ->
                file.readLines().withIndex().filter { asks.containsMatchIn(it.value) }
                    .map { "${file.name}:${it.index + 1}" }
            }
        assertEquals(emptyList<String>(), found.toList())
    }

    @Test fun oneAndManyAreToldApartAsEnglishDoes() {
        fun tracks(count: Int) = app.countText(R.plurals.track_count, count, count)
        for (language in listOf("ru-rRU", "ja-rJP", "fr-rFR", "ar-rEG", "en-rGB")) {
            RuntimeEnvironment.setQualifiers(language)
            fun digits(count: Int) =
                String.format(app.resources.configuration.locales[0], "%d", count)
            assertEquals(
                language,
                listOf("${digits(0)} tracks", "${digits(1)} track", "${digits(21)} tracks"),
                listOf(0, 1, 21).map(::tracks)
            )
        }
    }

    @Config(qualifiers = "ar-rEG")
    @Test
    fun aCountHasTheDigitsOfTheOtherNumbersOfAScreen() {
        val minutes = app.getString(R.string.album_minutes, 21).substringBefore(' ')
        assertEquals("$minutes tracks", app.countText(R.plurals.track_count, 21, 21))
    }

    // Fixes: Counts read wrong on phones in other languages
    @Config(qualifiers = "ru-rRU")
    @Test
    fun theTitleOfAListCountsInEnglishOnAPhoneInAnotherLanguage() {
        compose.setContent { OpenTuneTheme("dark") { TrackListTitle(21, {}) } }
        compose.onNodeWithText("21 tracks").assertIsDisplayed()
    }
}
