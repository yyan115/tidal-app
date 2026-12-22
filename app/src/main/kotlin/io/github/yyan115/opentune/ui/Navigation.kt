package io.github.yyan115.opentune.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yyan115.opentune.R

/**
 * The places that the navigation offers. A listener who has not signed in has [Device] only, so the
 * navigation is not shown.
 */
enum class Destination(val tag: String, @androidx.annotation.StringRes val title: Int) {
    Home("home", R.string.nav_home),
    Search("search", R.string.nav_search),
    Library("library", R.string.nav_library),
    Device("device", R.string.nav_device);

    val icon: ImageVector get() = when (this) {
        Home -> OpenTuneIcons.Headphones
        Search -> OpenTuneIcons.Search
        Library -> OpenTuneIcons.LibraryMusic
        Device -> OpenTuneIcons.Device
    }
}

@Composable
fun OpenTuneRail(
    destinations: List<Destination>,
    selected: Destination,
    onSelect: (Destination) -> Unit
) {
    // The sides are kept clear by the row that holds the rail. Padding for them here would take the
    // width of the labels, since the rail is only 84 dp wide.
    Column(
        Modifier.width(84.dp).fillMaxHeight().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)
        ).padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        destinations.forEach { destination ->
            val color = if (selected == destination) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Column(
                Modifier.fillMaxWidth().heightIn(
                    min = 72.dp
                ).testTag("nav-${destination.tag}").selectable(
                    selected == destination,
                    role = Role.Tab,
                    onClick = { onSelect(destination) }
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(destination.icon, null, Modifier.size(22.dp), tint = color)
                Text(
                    stringResource(destination.title),
                    Modifier.padding(top = 6.dp),
                    fontFamily = AppFonts.body,
                    fontSize = 9.sp,
                    maxLines = 1,
                    color = color
                )
            }
        }
    }
}

@Composable
fun OpenTuneNavigation(
    destinations: List<Destination>,
    selected: Destination,
    onSelect: (Destination) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(
            horizontal = 12.dp,
            vertical = 4.dp
        ),
        horizontalArrangement = Arrangement.SpaceAround
    ) {
        destinations.forEach { destination ->
            val active = destination == selected
            Column(
                Modifier.weight(1f).heightIn(min = 58.dp).testTag("nav-${destination.tag}")
                    .selectable(active, role = Role.Tab, onClick = { onSelect(destination) }),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                val color = if (active) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Icon(destination.icon, null, Modifier.size(22.dp), tint = color)
                Text(
                    stringResource(destination.title),
                    Modifier.padding(top = 6.dp),
                    fontFamily = AppFonts.body,
                    fontSize = 9.sp,
                    lineHeight = 13.sp,
                    maxLines = 1,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    color = color
                )
            }
        }
    }
}

@Composable
fun FilterTab(selected: Boolean, onClick: () -> Unit, label: String) {
    Column(
        Modifier.width(IntrinsicSize.Max).selectable(selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            label,
            fontFamily = AppFonts.body,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier.fillMaxWidth().height(1.5.dp).background(
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    androidx.compose.ui.graphics.Color.Transparent
                }
            )
        )
    }
}
