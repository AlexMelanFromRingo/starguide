package starguide.app.plan

import android.content.ActivityNotFoundException
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import starguide.app.R
import starguide.app.data.WeatherState
import starguide.app.ui.Fmt
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.KeyValue
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.currentLocale
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors
import starguide.core.i18n.L10n
import starguide.core.plan.CalendarNight
import starguide.core.plan.HourScore
import java.time.LocalDate
import kotlin.math.roundToInt

/** Карточка ночи: часы, Луна, погода по часам, цели, события, экспорт в календарь. */
@Composable
fun NightScreen(nav: Nav, date: String, onPlace: () -> Unit) {
    val day = remember(date) { runCatching { LocalDate.parse(date) }.getOrNull() }
    Column(Modifier.fillMaxSize().testTag("nightCard")) {
        if (day == null) {
            SubTopBar(stringResource(R.string.plan_night), onBack = nav::back)
            Box(Modifier.padding(16.dp)) { EmptyState(stringResource(R.string.plan_night), stringResource(R.string.plan_bad_date)) }
            return@Column
        }
        SubTopBar(nightTitle(day), onBack = nav::back)
        NightContent(nav, day, onPlace)
    }
}

@Composable
private fun NightContent(nav: Nav, day: LocalDate, onPlace: () -> Unit) {
    val container = LocalAppContainer.current
    val vm: NightViewModel = viewModel(key = "night_$day") { NightViewModel(container, day) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val fmt = rememberFmt(ui.zone)
    val c = LocalNightColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    SyncLanguage(vm::setLanguage)

    val n = ui.night
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp)) {
        when {
            ui.needPlace -> item {
                EmptyState(stringResource(R.string.place_need_title), stringResource(R.string.place_need_text), stringResource(R.string.plan_choose_place), onPlace)
            }
            n == null && ui.loading -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.accent) }
            }
            n == null -> item { EmptyState(stringResource(R.string.plan_night), stringResource(R.string.plan_calc_failed)) }
            else -> {
                item("summary") {
                    Panel { NightSummary(n, fmt) }
                    if (ui.weather is WeatherState.Error && !n.hasForecast) {
                        Text(stringResource(R.string.plan_forecast_unavailable), color = c.bad, modifier = Modifier.padding(top = 8.dp).testTag("weatherError"))
                    }
                }
                item("actions") {
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(
                            stringResource(R.string.plan_add_calendar),
                            { message = if (CalendarExport.addToCalendar(context, n, ui.zone)) null else context.getString(R.string.plan_no_calendar) },
                            Modifier.weight(1f).heightIn(min = 48.dp).testTag("addCalendar"),
                        )
                        SecondaryButton(
                            stringResource(R.string.plan_share_ics),
                            {
                                scope.launch {
                                    val ex = vm.icsExport()
                                    message = when {
                                        ex == null -> null
                                        ex.nights == 0 -> context.getString(R.string.plan_ics_none, ui.minScore)
                                        else -> try {
                                            context.startActivity(CalendarExport.shareIntent(context, CalendarExport.icsUri(context, ex.text)))
                                            null
                                        } catch (e: ActivityNotFoundException) {
                                            context.getString(R.string.plan_no_app)
                                        }
                                    }
                                }
                            },
                            Modifier.weight(1f).heightIn(min = 48.dp).testTag("shareIcsNight"),
                        )
                    }
                    Muted(stringResource(R.string.plan_share_ics_hint, ui.minScore), Modifier.padding(top = 6.dp))
                    message?.let { Text(it, color = c.mid, modifier = Modifier.padding(top = 4.dp)) }
                }
                item("twilight") {
                    SectionTitle(stringResource(R.string.plan_twilight_title))
                    TwilightPanel(n, fmt)
                }
                item("moon") {
                    SectionTitle(stringResource(R.string.plan_moon))
                    Panel {
                        val m = n.moon
                        KeyValue(stringResource(R.string.plan_moon_phase), m.phaseName)
                        KeyValue(stringResource(R.string.plan_moon_illumination), stringResource(R.string.plan_pct, (m.illumination * 100).roundToInt()))
                        KeyValue(stringResource(R.string.plan_moon_rise), fmt.time(m.rise))
                        KeyValue(stringResource(R.string.plan_moon_set), fmt.time(m.set))
                        KeyValue(stringResource(R.string.plan_moonless_hours), L10n.num(n.moonlessDarkHours, 1).let { stringResource(R.string.plan_hours_value, it) })
                    }
                }
                item("hoursTitle") {
                    SectionTitle(stringResource(R.string.plan_weather_by_hour))
                    if (!n.hasForecast) Muted(stringResource(R.string.plan_no_forecast_night), Modifier.padding(bottom = 6.dp))
                }
                item("hours") { HourTable(n, fmt) }
                item("targetsTitle") { SectionTitle(stringResource(R.string.plan_targets_title)) }
                if (n.topTargets.isEmpty()) item("noTargets") { Panel { Muted(stringResource(R.string.plan_targets_none)) } }
                items(n.topTargets, key = { "t_" + it.target.id }) { r -> TargetCard(r, fmt, nav, Modifier.padding(bottom = 8.dp)) }
                item("events") {
                    SectionTitle(stringResource(R.string.plan_events_title))
                    EventsPanel(n.events, fmt)
                }
            }
        }
    }
}

@Composable
private fun TwilightPanel(n: CalendarNight, fmt: Fmt) {
    val nb = n.night
    Panel {
        KeyValue(stringResource(R.string.plan_sunset), fmt.time(nb.sunset))
        KeyValue(stringResource(R.string.plan_civil_dusk), fmt.time(nb.civilDusk))
        KeyValue(stringResource(R.string.plan_nautical_dusk), fmt.time(nb.nauticalDusk))
        KeyValue(stringResource(R.string.plan_astro_dusk), fmt.time(nb.astroDusk))
        KeyValue(stringResource(R.string.plan_astro_dawn), fmt.time(nb.astroDawn))
        KeyValue(stringResource(R.string.plan_nautical_dawn), fmt.time(nb.nauticalDawn))
        KeyValue(stringResource(R.string.plan_civil_dawn), fmt.time(nb.civilDawn))
        KeyValue(stringResource(R.string.plan_sunrise), fmt.time(nb.sunrise))
    }
}

/** Таблица по часам: время, оценка, облака (нижние/средние/верхние), температура и точка росы, ветер, осадки, пояснения. */
@Composable
private fun HourTable(n: CalendarNight, fmt: Fmt) {
    val c = LocalNightColors.current
    Panel(padding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            Head(stringResource(R.string.plan_col_time), Modifier.width(52.dp))
            Head(stringResource(R.string.plan_col_score), Modifier.width(44.dp))
            Head(stringResource(R.string.plan_col_clouds), Modifier.weight(1f))
            Head(stringResource(R.string.plan_col_temp), Modifier.weight(0.8f))
            Head(stringResource(R.string.plan_col_wind), Modifier.weight(0.8f))
        }
        HorizontalDivider(color = c.line)
        n.hourly.forEachIndexed { i, h ->
            HourRow(h, fmt)
            if (i < n.hourly.lastIndex) HorizontalDivider(color = c.line)
        }
    }
}

@Composable
private fun Head(text: String, modifier: Modifier) {
    Text(text, modifier, color = LocalNightColors.current.dim, fontSize = 12.sp, maxLines = 1)
}

@Composable
private fun HourRow(h: HourScore, fmt: Fmt) {
    val c = LocalNightColors.current
    val w = h.weather
    val locale = currentLocale()
    fun n0(x: Double) = String.format(locale, "%.0f", x)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(fmt.time(h.time), Modifier.width(52.dp), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.SemiBold)
            Box(Modifier.width(44.dp)) {
                val fill = c.score(h.score)
                Box(
                    Modifier.size(width = 36.dp, height = 26.dp).clip(RoundedCornerShape(6.dp)).background(fill)
                        .semantics { contentDescription = h.score.toString() },
                    contentAlignment = Alignment.Center,
                ) { Text(h.score.toString(), color = if (h.score >= 20) c.bg else c.dim, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
            }
            Column(Modifier.weight(1f)) {
                if (w == null) {
                    Text("—", color = c.dim)
                } else {
                    Text(stringResource(R.string.plan_pct, w.cloudTotal), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.plan_cloud_layers, w.cloudLow, w.cloudMid, w.cloudHigh), color = c.dim, fontSize = 11.sp, maxLines = 1)
                }
            }
            Column(Modifier.weight(0.8f)) {
                Text(w?.temperatureC?.let { stringResource(R.string.plan_temp, n0(it)) } ?: "—", style = MaterialTheme.typography.bodyMedium)
                w?.dewPointC?.let { Text(stringResource(R.string.plan_dew_point, n0(it)), color = if (h.dewRisk) c.accent else c.dim, fontSize = 11.sp, maxLines = 1) }
            }
            Column(Modifier.weight(0.8f)) {
                val wind = w?.windKmh
                Text(wind?.let { stringResource(R.string.plan_kmh, n0(it)) } ?: "—", style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                w?.precipProb?.takeIf { it > 0 }?.let { Text(stringResource(R.string.plan_precip, it), color = if (it > 40) c.bad else c.dim, fontSize = 11.sp, maxLines = 1) }
            }
        }
        val notes = h.notes
        if (notes.isNotEmpty()) Muted(notes.joinToString(" · "), Modifier.padding(top = 2.dp), maxLines = 3)
    }
}
