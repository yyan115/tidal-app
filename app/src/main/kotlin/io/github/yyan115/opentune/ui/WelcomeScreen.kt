package io.github.yyan115.opentune.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yyan115.opentune.R

/**
 * The first screen after installation. TIDAL is the main way to use the app. Local music is
 * available without an account.
 */
@Composable
fun WelcomeScreen(onSignIn: () -> Unit, onLocalOnly: () -> Unit) {
    Surface(
        Modifier.fillMaxSize().testTag("welcome"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(
                rememberScrollState()
            ).padding(horizontal = 16.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.weight(1f))
            Icon(
                OpenTuneIcons.Brand,
                null,
                Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                stringResource(R.string.brand_name),
                Modifier.padding(top = 20.dp),
                style = AppFonts.title(52, 58),
                textAlign = TextAlign.Center
            )
            Text(
                stringResource(R.string.welcome_tagline),
                Modifier.padding(top = 12.dp).padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            TuneButton(
                onClick = onSignIn,
                modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxWidth().padding(
                    horizontal = 16.dp
                ).heightIn(min = 52.dp).testTag("welcome-sign-in")
            ) { Text(stringResource(R.string.login_button)) }
            TextButton(
                onClick = onLocalOnly,
                modifier = Modifier.padding(
                    top = 8.dp
                ).heightIn(min = 48.dp).testTag("welcome-local")
            ) { Text(stringResource(R.string.welcome_local), textAlign = TextAlign.Center) }
            // One sentence for each line, both in the largest size at which the longer one fits.
            WelcomeNote(
                listOf(
                    stringResource(R.string.welcome_note),
                    stringResource(R.string.welcome_risk)
                ),
                Modifier.padding(top = 16.dp)
            )
        }
    }
}

/**
 * Lines of small text that each stay on one line where they can. They share one font size, from
 * 12 sp down to 8 sp, so that the longest line fits the width. Where none fits, they wrap at 12 sp.
 */
@Composable
private fun WelcomeNote(lines: List<String>, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val base = MaterialTheme.typography.bodySmall
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val fitting = remember(lines, width, base) {
            (24 downTo 16).map { it / 2f }
                .firstOrNull { size ->
                    lines.all {
                        measurer.measure(
                            it,
                            base.copy(fontSize = size.sp),
                            maxLines = 1,
                            softWrap = false
                        ).size.width <= width
                    }
                }
        }
        // With large text on a narrow phone no small size fits, and the lines wrap instead.
        val size = fitting ?: 12f
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            lines.forEach {
                Text(
                    it,
                    style = base.copy(fontSize = size.sp),
                    softWrap = fitting == null,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
