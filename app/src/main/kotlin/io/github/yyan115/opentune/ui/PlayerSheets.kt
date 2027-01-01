package io.github.yyan115.opentune.ui

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.countString
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.data.logFault
import io.github.yyan115.opentune.playback.EqualizerInfo
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The minutes until [endsAt], a time on the clock of the time since the start of the phone. */
private fun minutesUntil(endsAt: Long) =
    ((endsAt - SystemClock.elapsedRealtime() + 59_999) / 60_000).toInt().coerceAtLeast(0)

/**
 * Minutes left on the sleep timer, refreshed every 20 seconds. Null when no timed sleep timer runs.
 * The number is there from the first frame on, so a timer never shows as run out when it appears.
 */
@Composable
fun rememberSleepMinutes(endsAt: Long): State<Int?> {
    val left = remember(endsAt) {
        mutableStateOf(if (endsAt > 0) minutesUntil(endsAt) else null)
    }
    LaunchedEffect(endsAt) {
        while (endsAt > 0) {
            delay(20_000)
            left.value = minutesUntil(endsAt)
        }
    }
    return left
}

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun SleepTimerSheet(state: AppState, vm: MainViewModel, onClose: () -> Unit) {
    val remaining by rememberSleepMinutes(state.sleepEndsAt)
    val active = state.sleepEndsAt > 0 || state.sleepAtTrackEnd
    AppSheet(onDismissRequest = onClose) {
        // A phone on its side is lower than the sheet, so it scrolls.
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
        ) {
            Text(
                stringResource(R.string.sleep_title),
                Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                when {
                    state.sleepAtTrackEnd -> stringResource(R.string.sleep_status_track_end)

                    state.sleepEndsAt > 0 -> stringResource(
                        R.string.sleep_status_timed,
                        remaining ?: 0
                    )

                    else -> stringResource(R.string.sleep_status_idle)
                },
                Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            listOf(15, 30, 45, 60, 90).forEach { minutes ->
                SettingRow(
                    OpenTuneIcons.Timer,
                    countString(R.plurals.sleep_minutes, minutes, minutes),
                    onClick = {
                        vm.setSleepTimer(minutes)
                        onClose()
                    }
                )
            }
            SettingRow(OpenTuneIcons.SkipNext, stringResource(R.string.sleep_track_end), onClick = {
                vm.setSleepTimer(0, endOfTrack = true)
                onClose()
            })
            if (active) {
                SettingRow(
                    OpenTuneIcons.Close,
                    stringResource(R.string.sleep_turn_off),
                    onClick = {
                        vm.setSleepTimer(0)
                        onClose()
                    }
                )
            }
        }
    }
}

/**
 * The number of entries that the list of presets shows at a time. The last one shows in half, which
 * tells that the list scrolls.
 */
private const val VISIBLE_ENTRIES = 4.5f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerSheet(settings: Settings, onChange: (Settings) -> Unit, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val info = remember {
        EqualizerInfo.read(context) {
            context.logFault(
                io.github.yyan115.opentune.data.Fault.EQUALIZER_FAILED,
                "bands not read",
                it
            )
        }
    }
    AppSheet(onDismissRequest = onClose) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(
                rememberScrollState()
            ).padding(horizontal = 24.dp).padding(bottom = 24.dp)
        ) {
            Text(stringResource(R.string.eq_title), style = MaterialTheme.typography.headlineSmall)
            if (info == null) {
                Text(
                    stringResource(R.string.eq_unavailable),
                    Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@Column
            }
            // The whole row is the switch, so that a screen reader reads its label with it and the
            // finger has a large target.
            Row(
                Modifier.fillMaxWidth().padding(
                    top = 8.dp
                ).toggleable(settings.equalizer, role = Role.Switch, onValueChange = {
                    onChange(settings.copy(equalizer = it))
                }),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.eq_use),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium
                )
                Switch(settings.equalizer, null)
            }
            val levels = List(info.bands) { settings.equalizerLevels.getOrNull(it) ?: 0 }
            val presets = info.choices(stringResource(R.string.eq_flat))
            val customName = stringResource(R.string.eq_custom)
            val chosen = if (settings.equalizerUsesCustom) {
                customName
            } else {
                presets.firstOrNull { it.second == levels }?.first
                    ?: customName
            }
            var presetMenu by remember { mutableStateOf(false) }
            // The height of an entry follows the text size. A hidden entry that takes no room in
            // the sheet is measured before the menu opens, so that the menu has its height from its
            // first frame and does not open above the field and then jump below it.
            var entryHeight by remember { mutableIntStateOf(0) }
            Box(
                Modifier.clearAndSetSemantics { }.layout { measurable, constraints ->
                    entryHeight =
                        measurable.measure(constraints.copy(minWidth = 0, minHeight = 0)).height
                    layout(0, 0) { }
                }
            ) { DropdownMenuItem(text = { Text(" ") }, onClick = { }) }
            val density = LocalDensity.current
            // The field is as inactive as the bands while the equalizer is off, and the list shows
            // four and a half entries at a time, so that it opens below the field and the half
            // entry shows that the list scrolls.
            ExposedDropdownMenuBox(presetMenu && settings.equalizer, {
                presetMenu = it && settings.equalizer
            }, Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                OutlinedTextField(
                    chosen,
                    {
                    },
                    Modifier.fillMaxWidth().menuAnchor(
                        ExposedDropdownMenuAnchorType.PrimaryNotEditable
                    ),
                    enabled = settings.equalizer,
                    readOnly = true,
                    singleLine = true,
                    label = { Text(stringResource(R.string.eq_preset)) },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(presetMenu && settings.equalizer)
                    }
                )
                ExposedDropdownMenu(presetMenu && settings.equalizer, { presetMenu = false }) {
                    val scroll = rememberScrollState()
                    // The menu scrolls inside its own height, so the list gets a height of its own
                    // only when the height of an entry is known.
                    val limit = if (entryHeight == 0) {
                        Modifier
                    } else {
                        Modifier.heightIn(
                            max = with(density) { (entryHeight * VISIBLE_ENTRIES).toDp() }
                        ).verticalScroll(scroll)
                    }
                    Column(limit) {
                        presets.forEachIndexed { index, (name, preset) ->
                            DropdownMenuItem(text = { Text(name) }, onClick = {
                                onChange(
                                    settings.copy(
                                        equalizerLevels = preset,
                                        equalizerUsesCustom = false
                                    )
                                )
                                presetMenu = false
                            }, modifier = Modifier.choiceSemantics(chosen == name))
                        }
                        DropdownMenuItem(text = {
                            Text(customName)
                        }, modifier = Modifier.choiceSemantics(chosen == customName), onClick = {
                            val custom = List(info.bands) {
                                settings.equalizerCustom.getOrNull(it)
                                    ?: levels[it]
                            }
                            onChange(
                                settings.copy(
                                    equalizerLevels = custom,
                                    equalizerCustom = custom,
                                    equalizerUsesCustom = true
                                )
                            )
                            presetMenu = false
                        })
                    }
                }
            }
            val label = MaterialTheme.typography.labelMedium
            val frequencies = info.centerHz.map { hz ->
                if (hz >= 1000) {
                    stringResource(R.string.unit_khz, (hz / 1000).toString())
                } else {
                    stringResource(R.string.unit_hz, hz)
                }
            }
            val gains = listOf(info.minLevel, info.maxLevel, 0).map {
                stringResource(R.string.unit_db, it / 100f)
            }
            // The labels have the width of the widest one, whatever the size of the text, so that
            // the sliders line up.
            val measurer = rememberTextMeasurer()
            val frequencyWidth = with(density) {
                frequencies.maxOf { measurer.measure(it, label).size.width }.toDp()
            }
            val gainWidth =
                with(density) { gains.maxOf { measurer.measure(it, label).size.width }.toDp() }
            levels.forEachIndexed { band, level ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        frequencies[band],
                        Modifier.width(frequencyWidth),
                        style = label,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        rememberSliderStateOf(
                            level.toFloat(),
                            info.minLevel.toFloat()..info.maxLevel.toFloat()
                        ),
                        { value ->
                            val moved = levels.toMutableList().also { it[band] = value.toInt() }
                            onChange(
                                settings.copy(
                                    equalizerLevels = moved,
                                    equalizerCustom = moved,
                                    equalizerUsesCustom = true
                                )
                            )
                        },
                        // The frequency beside the slider is its name for a screen reader.
                        Modifier.weight(1f).semantics {
                            contentDescription = frequencies[band]
                        },
                        enabled = settings.equalizer
                    )
                    Text(
                        stringResource(R.string.unit_db, level / 100f),
                        Modifier.width(gainWidth),
                        style = label,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End
                    )
                }
            }
        }
    }
}

@Composable
fun NormalizationDialog(current: String, onPick: (String) -> Unit, onClose: () -> Unit) {
    val options = listOf(
        Triple(
            "off",
            stringResource(R.string.normalization_off),
            stringResource(R.string.normalization_off_hint)
        ),
        Triple(
            "track",
            stringResource(R.string.normalization_track),
            stringResource(R.string.normalization_track_hint)
        ),
        Triple(
            "album",
            stringResource(R.string.normalization_album),
            stringResource(R.string.normalization_album_hint)
        )
    )
    AppDialog(onDismissRequest = onClose, title = {
        Text(stringResource(R.string.normalization_title))
    }, text = {
        Column(Modifier.selectableGroup()) {
            options.forEach { (value, label, description) ->
                Row(
                    Modifier.fillMaxWidth().choiceOption(current == value) {
                        onPick(value)
                        onClose()
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(current == value, onClick = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Text(
                stringResource(R.string.normalization_note),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }, confirmButton = {
        DialogDismiss(onClick = onClose) { Text(stringResource(R.string.action_close)) }
    })
}
