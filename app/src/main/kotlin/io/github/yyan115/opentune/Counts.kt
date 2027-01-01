package io.github.yyan115.opentune

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/*
 * The app has English texts only, and Android picks the form of a plural by the first language of
 * the phone, so that a Russian phone shows "21 track" and a Japanese one "1 tracks". Every count of
 * the app goes through these two, which follow the rules of English.
 */

/**
 * The plural [id] for [count], filled with [args]. The digits are those of the phone, as in every
 * other text of the app.
 */
fun Context.countText(@PluralsRes id: Int, count: Int, vararg args: Any): String = String.format(
    resources.configuration.locales[0],
    english().getQuantityText(id, count).toString(),
    *args
)

/** As [countText], on a screen. */
@Composable
fun countString(@PluralsRes id: Int, count: Int, vararg args: Any): String {
    // A change of the settings of the phone draws the text again.
    LocalConfiguration.current
    return LocalContext.current.countText(id, count, *args)
}

private var made: Pair<Configuration, Resources>? = null

/** The texts of the app as an English phone reads them, made once for each state of the phone. */
private fun Context.english(): Resources {
    val now = resources.configuration
    // An English phone has the right rules, and its own form of English.
    if (now.locales[0].language == Locale.ENGLISH.language) return resources
    made?.takeIf { it.first == now }?.let { return it.second }
    val wanted = Configuration().apply { setLocale(Locale.ENGLISH) }
    return createConfigurationContext(wanted).resources.also { made = Configuration(now) to it }
}
