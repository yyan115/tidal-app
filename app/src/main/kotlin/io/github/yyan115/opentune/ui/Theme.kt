package io.github.yyan115.opentune.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection

/** The theme that is active, for the parts of the interface that depend on whether it is dark. */
val LocalAppTheme = staticCompositionLocalOf { appThemes.first { it.id == "dark" } }

/**
 * Applies the theme with the given id, or the one that matches the device when the id is
 * [SYSTEM_THEME].
 */
@Composable
fun OpenTuneTheme(themeId: String, content: @Composable () -> Unit) {
    val theme = themeFor(themeId, isSystemInDarkTheme())
    val screen = LocalLayoutDirection.current
    CompositionLocalProvider(LocalAppTheme provides theme, LocalThemeFonts provides theme.fonts) {
        MaterialTheme(
            colorScheme = theme.scheme,
            typography = themeTypography(theme.fonts).each { it.readByWords(screen) },
            shapes = theme.shapes,
            content = content
        )
    }
}

/**
 * On a mirrored screen a text takes the direction of its words, so that the numbers and the full
 * stops of an English text stay where they belong. Its lines stay at the start side of the screen.
 */
internal fun TextStyle.readByWords(screen: LayoutDirection) = if (screen == LayoutDirection.Rtl) {
    copy(textDirection = TextDirection.Content, textAlign = TextAlign.Right)
} else {
    this
}

/** The end side of the screen, also for words that run the other way. */
@Composable
@ReadOnlyComposable
internal fun endOfScreen() =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Left else TextAlign.End

private fun Typography.each(change: (TextStyle) -> TextStyle) = copy(
    displayLarge = change(displayLarge),
    displayMedium = change(displayMedium),
    displaySmall = change(displaySmall),
    headlineLarge = change(headlineLarge),
    headlineMedium = change(headlineMedium),
    headlineSmall = change(headlineSmall),
    titleLarge = change(titleLarge),
    titleMedium = change(titleMedium),
    titleSmall = change(titleSmall),
    bodyLarge = change(bodyLarge),
    bodyMedium = change(bodyMedium),
    bodySmall = change(bodySmall),
    labelLarge = change(labelLarge),
    labelMedium = change(labelMedium),
    labelSmall = change(labelSmall)
)

/**
 * Material's type scale in the typefaces of a theme. Headlines use the display face and everything
 * else uses the body face.
 */
fun themeTypography(fonts: ThemeFonts): Typography {
    val base = Typography()
    val display = fonts.display
    val weight = fonts.displayWeight
    val tracking = fonts.displayTracking
    val body = fonts.body
    return Typography(
        displayLarge = base.displayLarge.copy(
            fontFamily = display,
            fontWeight = weight,
            letterSpacing = tracking
        ),
        displayMedium = base.displayMedium.copy(
            fontFamily = display,
            fontWeight = weight,
            letterSpacing = tracking
        ),
        displaySmall = base.displaySmall.copy(
            fontFamily = display,
            fontWeight = weight,
            letterSpacing = tracking
        ),
        headlineLarge = base.headlineLarge.copy(
            fontFamily = display,
            fontWeight = weight,
            letterSpacing = tracking
        ),
        headlineMedium = base.headlineMedium.copy(
            fontFamily = display,
            fontWeight = weight,
            letterSpacing = tracking
        ),
        headlineSmall = base.headlineSmall.copy(
            fontFamily = display,
            fontWeight = weight,
            letterSpacing = tracking
        ),
        titleLarge = base.titleLarge.copy(
            fontFamily = display,
            fontWeight = weight,
            letterSpacing = tracking
        ),
        titleMedium = base.titleMedium.copy(fontFamily = body, fontWeight = FontWeight.Medium),
        titleSmall = base.titleSmall.copy(fontFamily = body, fontWeight = FontWeight.Medium),
        bodyLarge = base.bodyLarge.copy(fontFamily = body),
        bodyMedium = base.bodyMedium.copy(fontFamily = body),
        bodySmall = base.bodySmall.copy(fontFamily = body),
        labelLarge = base.labelLarge.copy(fontFamily = body),
        labelMedium = base.labelMedium.copy(fontFamily = body),
        labelSmall = base.labelSmall.copy(fontFamily = body)
    )
}
