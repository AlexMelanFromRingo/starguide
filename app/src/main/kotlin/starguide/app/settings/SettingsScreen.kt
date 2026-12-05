package starguide.app.settings

import android.Manifest
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import starguide.app.AppLanguage
import starguide.app.R
import starguide.app.data.Settings
import starguide.app.ui.AboutRoute
import starguide.app.ui.AppIcons
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.MyCameraRoute
import starguide.app.ui.Nav
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.RawCopiesRow
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.components.WarningText
import starguide.app.ui.components.rememberNotificationAccess
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors

private val BORTLE = intArrayOf(
    R.string.bortle_1, R.string.bortle_2, R.string.bortle_3, R.string.bortle_4, R.string.bortle_5,
    R.string.bortle_6, R.string.bortle_7, R.string.bortle_8, R.string.bortle_9,
)

fun bortleText(b: Int): Int = BORTLE[(b - 1).coerceIn(0, 8)]

@Composable
fun SettingsScreen(nav: Nav, onPlace: () -> Unit) {
    val container = LocalAppContainer.current
    val s by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    fun update(f: (Settings) -> Settings) = scope.launch { container.settings.update(f) }
    val notif = rememberNotificationAccess { ok -> if (ok) update { it.copy(notifyEnabled = true) } }

    Column(Modifier.fillMaxSize()) {
        SubTopBar(stringResource(R.string.settings_title), onBack = nav::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            SectionTitle(stringResource(R.string.settings_section_place))
            Panel {
                val place = s.place
                val fmt = rememberFmt(place?.zone() ?: java.time.ZoneId.systemDefault())
                Text(
                    if (place == null) stringResource(R.string.place_unknown)
                    else stringResource(R.string.place_coords, place.name.ifBlank { stringResource(R.string.place_manual) }, fmt.deg(place.location.latDeg), fmt.deg(place.location.lonDeg)),
                )
                SecondaryButton(stringResource(R.string.settings_change_place), onPlace, Modifier.padding(top = 8.dp))
            }

            SectionTitle(stringResource(R.string.settings_section_sky))
            Panel {
                var bortle by remember(s.skyBortle) { mutableIntStateOf(s.skyBortle) }
                Text(stringResource(R.string.settings_bortle, bortle, stringResource(bortleText(bortle))))
                AppSlider(bortle.toFloat(), 1f..9f, 7, { bortle = it.toInt() }, { update { it.copy(skyBortle = bortle) } }, Modifier.testTag("bortle"))
            }

            SectionTitle(stringResource(R.string.settings_section_notify))
            Panel {
                // переключатель «вкл» только если уведомления и включены в приложении, и разрешены системой
                SwitchRow(stringResource(R.string.settings_notify), null, s.notifyEnabled && notif.allowed, Modifier.testTag("notifySwitch")) { on ->
                    update { it.copy(notifyEnabled = on) }
                    if (on && !notif.allowed) notif.request()
                }
                if (s.notifyEnabled && !notif.allowed) {
                    WarningText(stringResource(R.string.notify_blocked), Modifier.padding(top = 4.dp).clickable(role = Role.Button) { notif.request() })
                }
                var min by remember(s.notifyMinScore) { mutableIntStateOf(s.notifyMinScore) }
                Text(stringResource(R.string.settings_notify_min, min), Modifier.padding(top = 8.dp))
                AppSlider(min.toFloat(), 40f..90f, 9, { min = it.toInt() }, { update { it.copy(notifyMinScore = min) } })
            }

            SectionTitle(stringResource(R.string.settings_section_guide))
            Panel {
                SwitchRow(stringResource(R.string.settings_voice), stringResource(R.string.settings_voice_hint), s.voiceGuide) { on -> update { it.copy(voiceGuide = on) } }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = LocalNightColors.current.line)
                SwitchRow(stringResource(R.string.settings_haptics), null, s.haptics) { on -> update { it.copy(haptics = on) } }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = LocalNightColors.current.line)
                Muted(stringResource(if (s.compassCorrection.size == 9) R.string.settings_calibration_set else R.string.settings_calibration_none))
                SecondaryButton(
                    stringResource(R.string.settings_reset_calibration),
                    { update { it.copy(compassCorrection = emptyList(), fovScale = 1.0) } },
                    Modifier.padding(top = 8.dp),
                    enabled = s.compassCorrection.isNotEmpty() || s.fovScale != 1.0,
                )
            }

            SectionTitle(stringResource(R.string.settings_section_display))
            Panel {
                SwitchRow(stringResource(R.string.settings_red), stringResource(R.string.settings_red_hint), s.redMode, Modifier.testTag("redSwitch")) { on -> update { it.copy(redMode = on) } }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = LocalNightColors.current.line)
                LanguagePicker()
            }

            SectionTitle(stringResource(R.string.plat_storage))
            Panel(Modifier.testTag("storage")) {
                // временные копии RAW (для сложения) — размер считается в фоне, удаление с подтверждением
                var rawBytes by remember { mutableLongStateOf(0L) }
                var refresh by remember { mutableIntStateOf(0) }
                LaunchedEffect(refresh) {
                    rawBytes = withContext(Dispatchers.IO) { runCatching { container.sessions.totalBytes() }.getOrDefault(0L) }
                }
                RawCopiesRow(rawBytes, onDelete = {
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { container.sessions.deleteAll() } }
                        refresh++
                    }
                }, hint = true)
                Muted(stringResource(R.string.plat_raw_auto), Modifier.padding(top = 4.dp))
            }

            SectionTitle("")
            Panel {
                LinkRow(stringResource(R.string.settings_my_camera)) { nav.to(MyCameraRoute) }
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = LocalNightColors.current.line)
                LinkRow(stringResource(R.string.settings_about)) { nav.to(AboutRoute) }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun LanguagePicker() {
    val context = LocalContext.current
    var current by remember { mutableStateOf(AppLanguage.current(context)) }
    val c = LocalNightColors.current
    Text(stringResource(R.string.settings_language))
    if (!AppLanguage.canChoose) {
        Muted(stringResource(R.string.settings_language_old))
        return
    }
    // переносятся целыми чипами: названия языков не рвутся посреди слова и не сжимаются в столбик
    FlowRow(
        Modifier.padding(top = 6.dp).testTag("languages"),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
    ) {
        for (tag in AppLanguage.options) {
            FilterChip(
                selected = current == tag,
                onClick = { current = tag; AppLanguage.set(context, tag) },
                label = { Text(if (tag.isEmpty()) stringResource(R.string.settings_language_system) else AppLanguage.nativeName(tag), maxLines = 1, softWrap = false) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = c.accent, selectedLabelColor = c.onAccent, labelColor = c.ink),
            )
        }
    }
}

@Composable
fun SwitchRow(title: String, hint: String?, checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val c = LocalNightColors.current
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (hint != null) Muted(hint)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.line, uncheckedThumbColor = c.dim, uncheckedBorderColor = c.line),
        )
    }
}

@Composable
fun AppSlider(value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    Slider(
        value = value, onValueChange = onChange, onValueChangeFinished = onDone, valueRange = range, steps = steps, modifier = modifier,
        colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent, inactiveTrackColor = c.line, activeTickColor = c.onAccent, inactiveTickColor = c.dim),
    )
}

@Composable
private fun LinkRow(text: String, onClick: () -> Unit) {
    val c = LocalNightColors.current
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Icon(AppIcons.Chevron, null, tint = c.dim)
    }
}
