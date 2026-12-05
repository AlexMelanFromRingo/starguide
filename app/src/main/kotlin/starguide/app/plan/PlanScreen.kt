package starguide.app.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.R
import starguide.app.camera.exposureText
import starguide.app.data.WeatherState
import starguide.app.ui.AppIcons
import starguide.app.ui.CaptureRoute
import starguide.app.ui.Fmt
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.NightRoute
import starguide.app.ui.ObjectRoute
import starguide.app.ui.SkyRoute
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.NotificationCard
import starguide.app.ui.components.rememberNotificationAccess
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.components.WarningText
import starguide.app.ui.currentLocale
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.BigNumber
import starguide.app.ui.theme.LocalNightColors
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.plan.CalendarNight
import starguide.core.plan.HourScore
import starguide.core.plan.NightKind
import starguide.core.plan.RankedTarget
import starguide.core.plan.ScoreWindow
import starguide.core.plan.SkyEvent
import starguide.core.plan.Target
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanScreen(nav: Nav, onPlace: () -> Unit) {
    val container = LocalAppContainer.current
    val vm: PlanViewModel = viewModel { PlanViewModel(container) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val fmt = rememberFmt(ui.zone)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportResult by remember { mutableStateOf<ExportResult?>(null) }
    var targetsAnyway by rememberSaveable(ui.tonightDate?.toString()) { mutableStateOf(false) }
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val notif = rememberNotificationAccess()

    SyncLanguage(vm::setLanguage)
    LifecycleStartEffect(vm) {
        vm.onStart()
        onStopOrDispose { }
    }

    val guard = rememberBrightScreenGuard()
    val share: () -> Unit = {
        guard.launch { scope.launch { exportResult = CalendarExport.shareIcs(context, vm.icsExport()) } }
    }

    PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().testTag("planList"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        ) {
            when {
                !ui.settingsLoaded -> item("loading") { Loading() }
                ui.needPlace -> item("place") {
                    EmptyState(
                        title = stringResource(R.string.place_need_title),
                        text = stringResource(R.string.place_need_text),
                        action = stringResource(R.string.plan_choose_place),
                        onAction = onPlace,
                        modifier = Modifier.testTag("needPlace"),
                    )
                }
                else -> {
                    item("tonight") { TonightPanel(ui, fmt) { d -> nav.to(NightRoute(d.toString())) } }
                    item("weather") { WeatherStatus(ui.weather, ui.now, ui.refreshing, vm::refresh, Modifier.padding(top = 10.dp)) }
                    // уведомления о ясной ночи включены, но система их не пропустит (Android 13+ — нужно разрешение)
                    if (settings.loaded && settings.notifyEnabled && !notif.allowed) item("notify") {
                        NotificationCard(
                            stringResource(R.string.notify_allow_plan), notif, Modifier.padding(top = 10.dp),
                            secondary = stringResource(R.string.notify_turn_off),
                        ) { scope.launch { container.settings.update { it.copy(notifyEnabled = false) } } }
                    }
                    if (ui.failed) item("failed") { WarningText(stringResource(R.string.plan_calc_failed), Modifier.padding(top = 8.dp), error = true) }
                    ui.tonight?.let { n ->
                        item("hours") {
                            SectionTitle(stringResource(R.string.plan_hours_title))
                            HourStrip(n, fmt, ui.now)
                        }
                        item("windows") {
                            SectionTitle(stringResource(R.string.plan_windows_title))
                            WindowsPanel(ui.windows, fmt, astronomyOnly = !n.hasForecast)
                        }
                        item("targetsTitle") { SectionTitle(stringResource(R.string.plan_targets_tonight)) }
                        // пасмурная ночь: не предлагаем пять «Снять» — список свёрнут под «Цели всё равно»
                        val overcast = n.hasForecast && n.score < OVERCAST_SCORE
                        if (n.topTargets.isEmpty()) {
                            item("noTargets") { Panel { Muted(stringResource(R.string.plan_targets_none)) } }
                        } else if (overcast && !targetsAnyway) {
                            item("noWindow") {
                                Panel(Modifier.testTag("noGoodWindow")) {
                                    Text(stringResource(R.string.plan_no_window_title), style = MaterialTheme.typography.titleMedium)
                                    Muted(stringResource(R.string.plan_no_window_text), Modifier.padding(top = 4.dp))
                                    TextButton(onClick = { targetsAnyway = true }, Modifier.heightIn(min = 48.dp).testTag("targetsAnyway")) {
                                        Text(stringResource(R.string.plan_targets_anyway, n.topTargets.size), color = LocalNightColors.current.accent)
                                    }
                                }
                            }
                        }
                        if (!overcast || targetsAnyway) {
                            items(n.topTargets, key = { "t_" + it.target.id }) { r ->
                                TargetCard(r, fmt, nav, Modifier.padding(bottom = 8.dp), byWeather = n.hasForecast)
                            }
                        }
                    }
                    item("calendar") {
                        SectionTitle(stringResource(R.string.plan_calendar_title))
                        CalendarPanel(ui, fmt, onDay = { nav.to(NightRoute(it.toString())) }, onPage = vm::showPage)
                    }
                    item("events") {
                        val events = remember(ui.calendar, ui.tonightDate) {
                            ui.calendar.filter { ui.tonightDate == null || !it.night.eveningDate.isBefore(ui.tonightDate) }.flatMap { it.events }.sortedBy { it.time }
                        }
                        SectionTitle(stringResource(R.string.plan_events_title))
                        EventsPanel(events, fmt, loading = ui.calendarLoading && ui.calendar.isEmpty())
                    }
                    item("export") {
                        SecondaryButton(
                            stringResource(R.string.plan_share_ics_period, ui.minScore), share,
                            Modifier.padding(top = 14.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("shareIcs"),
                            enabled = ui.calendar.isNotEmpty(),
                        )
                        ExportMessage(exportResult, ui.minScore, Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

/** Сообщение об итоге экспорта (ничего — если всё прошло). */
@Composable
internal fun ExportMessage(r: ExportResult?, minScore: Int, modifier: Modifier = Modifier) {
    val text = when (r) {
        ExportResult.NO_NIGHTS -> stringResource(R.string.plan_ics_none, minScore)
        ExportResult.NO_APP -> stringResource(R.string.plan_no_app)
        ExportResult.NO_CALENDAR -> stringResource(R.string.plan_no_calendar)
        ExportResult.DONE, null -> return
    }
    WarningText(text, modifier)
}

/** Язык `core` следует за языком интерфейса; ViewModel пересобирает тексты при его смене. */
@Composable
internal fun SyncLanguage(onLang: (Lang) -> Unit) {
    val locales = LocalConfiguration.current.locales
    LaunchedEffect(locales) {
        val lang = Lang.fromTag(locales[0]?.language)
        L10n.lang = lang
        onLang(lang)
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = LocalNightColors.current.accent)
    }
}

// ---------- сегодняшняя ночь ----------

@Composable
private fun TonightPanel(ui: PlanUi, fmt: Fmt, onOpen: (LocalDate) -> Unit) {
    val c = LocalNightColors.current
    val n = ui.tonight
    val date = n?.night?.eveningDate ?: ui.tonightDate
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (date != null) nightTitle(date) else stringResource(R.string.plan_tonight),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).semantics { heading() }.testTag("nightTitle"),
            )
            if (date != null) {
                TextButton(onClick = { onOpen(date) }, modifier = Modifier.heightIn(min = 48.dp).testTag("openTonight")) {
                    Text(stringResource(R.string.plan_details), color = c.accent)
                    Icon(AppIcons.Chevron, null, Modifier.size(18.dp), tint = c.accent)
                }
            }
        }
        if (n == null) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
                Muted(stringResource(R.string.plan_calculating), Modifier.padding(start = 10.dp))
            }
            return@Panel
        }
        NightSummary(n, fmt)
    }
}

/** Темнота крупно, оценка, особенности ночи, Луна. Общая для «Плана» и карточки ночи. */
@Composable
internal fun NightSummary(n: CalendarNight, fmt: Fmt) {
    val c = LocalNightColors.current
    val nb = n.night
    Row(Modifier.padding(top = 8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).testTag("darkHeader")) {
            Text(stringResource(R.string.plan_dark), color = c.dim, style = MaterialTheme.typography.labelMedium)
            val ds = nb.darkStart
            val de = nb.darkEnd
            Text(
                if (ds != null && de != null) fmt.time(ds) + "–" + fmt.time(de) else "—",
                style = BigNumber, color = c.ink, maxLines = 1,
            )
        }
        ScoreBadge(n.score, n.hasForecast)
    }
    if (nb.kind != NightKind.NORMAL) {
        Text(nb.kind.description, color = c.warn, modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
    }
    Muted(
        stringResource(R.string.plan_sun_line, fmt.time(nb.sunset), fmt.time(nb.sunrise)),
        Modifier.padding(top = 4.dp),
    )
    n.bestWindow?.let { w ->
        Text(
            stringResource(R.string.plan_best_window, fmt.time(w.start), fmt.time(w.end)),
            Modifier.padding(top = 4.dp), color = c.score(w.maxScore).takeIf { w.maxScore >= 20 } ?: c.ink,
            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
        )
    }
    if (!n.hasForecast) Muted(stringResource(R.string.plan_no_forecast_night), Modifier.padding(top = 4.dp))
    MoonLine(n, fmt, Modifier.padding(top = 8.dp))
}

@Composable
internal fun MoonLine(n: CalendarNight, fmt: Fmt, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    val m = n.moon
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Moon, null, Modifier.size(20.dp), tint = c.dim)
        Column(Modifier.padding(start = 8.dp)) {
            Text(
                stringResource(R.string.plan_moon_line, stringResource(R.string.plan_moon), m.phaseName, stringResource(R.string.plan_pct, (m.illumination * 100).roundToInt())),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("moonLine"),
            )
            Muted(stringResource(R.string.plan_moon_rise_set, fmt.time(m.rise), fmt.time(m.set)))
        }
    }
}

@Composable
internal fun ScoreBadge(score: Int, hasForecast: Boolean, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    val fill = c.score(score)
    val label = stringResource(if (hasForecast) R.string.plan_score else R.string.plan_score_astro)
    Column(
        modifier
            .widthIn(min = 64.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (hasForecast) c.scoreFill(score) else c.panel)
            .border(1.dp, fill, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val ink = if (hasForecast) c.onScore(score) else c.ink
        Text(score.toString(), style = BigNumber.copy(fontSize = 28.sp, lineHeight = 30.sp), color = ink)
        Text(label, fontSize = 11.sp, color = ink, maxLines = 1)
    }
}

/** «Ночь 14–15 декабря» / «Night of December 14–15». */
@Composable
internal fun nightTitle(d: LocalDate): String = stringResource(R.string.plan_night_of, nightRange(d, currentLocale()))

internal fun nightRange(d: LocalDate, locale: Locale): String {
    val next = d.plusDays(1)
    val en = locale.language != "ru" && locale.language != "uk"
    val dayMonth = DateTimeFormatter.ofPattern(if (en) "MMMM d" else "d MMMM", locale)
    return when {
        d.month == next.month && en -> d.format(dayMonth) + "–" + next.dayOfMonth
        d.month == next.month -> "${d.dayOfMonth}–" + next.format(dayMonth)
        else -> d.format(dayMonth) + " – " + next.format(dayMonth)
    }
}

// ---------- погода ----------

@Composable
private fun WeatherStatus(w: WeatherState, now: Instant, refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            when (w) {
                WeatherState.Idle, WeatherState.Loading -> Muted(stringResource(R.string.plan_weather_loading))
                is WeatherState.Ready -> Muted(
                    stringResource(R.string.plan_weather_updated, forecastAge(w.forecast.fetchedAt, now)) +
                        if (w.stale) " · " + stringResource(R.string.plan_weather_stale) else "",
                    Modifier.testTag("weatherReady"),
                )
                is WeatherState.Error -> {
                    WarningText(
                        stringResource(R.string.plan_forecast_unavailable) + ": " + stringResource(w.messageRes),
                        Modifier.testTag("weatherError"), error = true,
                    )
                    w.cached?.let { Muted(stringResource(R.string.plan_weather_cached, forecastAge(it.fetchedAt, now))) }
                }
            }
            Text(stringResource(R.string.plan_attribution), color = c.dim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        }
        if (refreshing || w is WeatherState.Loading) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = c.accent, strokeWidth = 2.dp)
            }
        } else {
            IconButton(onClick = onRefresh, modifier = Modifier.testTag("refreshWeather")) {
                Icon(AppIcons.Refresh, stringResource(R.string.plan_refresh), tint = c.dim)
            }
        }
    }
}

/** «только что», «25 мин назад», «3 ч назад», иначе дата. */
@Composable
private fun forecastAge(fetchedAt: Instant, now: Instant): String {
    val d = Duration.between(fetchedAt, now)
    val min = d.toMinutes()
    return when {
        min < 1 -> stringResource(R.string.plan_age_now)
        min < 60 -> pluralStringResource(R.plurals.plan_age_minutes, min.toInt(), min.toInt())
        min < 48 * 60 -> (min / 60).toInt().let { pluralStringResource(R.plurals.plan_age_hours, it, it) }
        else -> (min / (24 * 60)).toInt().let { pluralStringResource(R.plurals.plan_age_days, it, it) }
    }
}

// ---------- полоса часов ----------

@Composable
private fun HourStrip(n: CalendarNight, fmt: Fmt, now: Instant) {
    val c = LocalNightColors.current
    Panel(padding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).testTag("hourStrip")) {
            for (h in n.hourly) HourCell(h, fmt, current = now >= h.time && now < h.time.plusSeconds(3600))
        }
        Row(Modifier.padding(top = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Muted(stringResource(R.string.plan_hours_legend), Modifier.weight(1f))
            if (n.hourly.any { it.dewRisk }) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(c.accent))
                Muted(stringResource(R.string.plan_dew_risk), Modifier.padding(start = 4.dp))
            }
        }
    }
}

@Composable
private fun HourCell(h: HourScore, fmt: Fmt, current: Boolean) {
    val c = LocalNightColors.current
    val fill = c.score(h.score)
    val cloud = h.weather?.cloudTotal
    val desc = stringResource(R.string.plan_hour_desc, fmt.time(h.time), h.score, cloud?.let { stringResource(R.string.plan_pct, it) } ?: "—") +
        if (h.dewRisk) ", " + stringResource(R.string.plan_dew_risk) else ""
    Column(
        Modifier.width(42.dp).padding(horizontal = 2.dp).semantics(mergeDescendants = true) { contentDescription = desc },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val t = h.time.atZone(fmt.zone)
        Text(if (t.minute == 0) t.hour.toString() else fmt.time(h.time), fontSize = 12.sp, color = if (current) c.accent else c.dim, maxLines = 1)
        Box(
            Modifier.padding(top = 2.dp).fillMaxWidth().height(34.dp).clip(RoundedCornerShape(6.dp)).background(c.scoreFill(h.score))
                .then(if (current) Modifier.border(2.dp, c.accent, RoundedCornerShape(6.dp)) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text(h.score.toString(), color = if (h.score >= 20) c.onScore(h.score) else c.dim, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Text(cloud?.let { "$it%" } ?: "—", fontSize = 11.sp, color = c.dim, modifier = Modifier.padding(top = 2.dp), maxLines = 1)
        Box(Modifier.padding(top = 2.dp).size(6.dp).clip(CircleShape).background(if (h.dewRisk) c.accent else Color.Transparent))
    }
}

// ---------- окна ----------

@Composable
private fun WindowsPanel(windows: List<ScoreWindow>, fmt: Fmt, astronomyOnly: Boolean) {
    val c = LocalNightColors.current
    Panel {
        if (windows.isEmpty()) {
            Muted(stringResource(R.string.plan_windows_none))
        }
        windows.forEachIndexed { i, w ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(fmt.weekdayDay(w.start), color = c.dim, style = MaterialTheme.typography.labelMedium)
                    Text(fmt.time(w.start) + "–" + fmt.time(w.end), style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
                }
                Column(horizontalAlignment = Alignment.End) {
                    ScorePill(w.maxScore)
                    w.meanCloud?.let { Muted(stringResource(R.string.plan_clouds_value, stringResource(R.string.plan_pct, it)), Modifier.padding(top = 2.dp)) }
                }
            }
            if (i < windows.lastIndex) androidx.compose.material3.HorizontalDivider(color = c.line)
        }
        if (astronomyOnly && windows.isNotEmpty()) Muted(stringResource(R.string.plan_windows_astro), Modifier.padding(top = 6.dp))
    }
}

@Composable
internal fun ScorePill(score: Int, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    val fill = c.score(score)
    Surface(modifier, shape = RoundedCornerShape(99.dp), color = c.scoreFill(score), contentColor = c.onScore(score), border = if (c.red) BorderStroke(1.dp, fill) else null) {
        Text(score.toString(), Modifier.padding(horizontal = 10.dp, vertical = 2.dp), fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

// ---------- цели ----------

/** Ночь с лучшей оценкой ниже этой — «хорошего окна нет»: цели свёрнуты. */
internal const val OVERCAST_SCORE = 20

/** Название цели с обозначением каталога: «M31 · Туманность Андромеды». */
internal fun targetTitle(t: Target): String = when (t) {
    is Target.Dso -> {
        val d = t.dso.designation
        val n = t.name
        // у объектов вне каталогов (Гиады, Петля Барнарда) обозначения нет — только название
        when {
            d.isEmpty() -> n.ifBlank { t.dso.nameEn.ifBlank { t.dso.nameRu } }
            n.isBlank() || n.equals(d, ignoreCase = true) -> d
            n.contains(d) -> n
            else -> "$d · $n"
        }
    }
    is Target.Planet -> t.name
}

@Composable
internal fun directionText(azDeg: Double): String {
    val ids = DIRECTIONS
    val i = (((azDeg % 360 + 360) % 360) / 45.0).roundToInt() % 8
    return stringResource(ids[i])
}

private val DIRECTIONS = intArrayOf(
    R.string.sky_dir_n, R.string.sky_dir_ne, R.string.sky_dir_e, R.string.sky_dir_se,
    R.string.sky_dir_s, R.string.sky_dir_sw, R.string.sky_dir_w, R.string.sky_dir_nw,
)

@Composable
internal fun TargetCard(r: RankedTarget, fmt: Fmt, nav: Nav, modifier: Modifier = Modifier, byWeather: Boolean = false) {
    val c = LocalNightColors.current
    val id = r.target.id
    val v = r.visibility
    Panel(
        modifier
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.plan_open_object)) { nav.to(ObjectRoute(id)) }
            .testTag("target"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(targetTitle(r.target), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            ScorePill(r.score, Modifier.padding(start = 8.dp))
        }
        Text(
            // «лучше всего по погоде» — с прогнозом время выбрано по облачности и Луне; иначе — по высоте в темноте
            stringResource(if (byWeather) R.string.plan_target_best_weather else R.string.plan_target_best, fmt.time(v.best), v.bestAltDeg.roundToInt(), directionText(v.bestAzDeg)),
            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier.padding(top = 4.dp),
        )
        val lens = r.lens
        val e = r.exposure
        if (lens != null) {
            val line = if (e != null) {
                lens.label + " · " + stringResource(R.string.plan_exposure_short, exposureText(e.recommendedS), e.frames, e.iso)
            } else {
                lens.label
            }
            Text(line, color = c.ink, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp))
        }
        if (r.reason.isNotBlank()) Muted(r.reason, Modifier.padding(top = 2.dp), maxLines = 3)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(stringResource(R.string.plan_point), { nav.tab(SkyRoute(id)) }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("targetPoint"))
            PrimaryButton(stringResource(R.string.plan_shoot), { nav.tab(CaptureRoute(id)) }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("targetShoot"))
        }
    }
}

// ---------- календарь ----------

@Composable
private fun CalendarPanel(ui: PlanUi, fmt: Fmt, onDay: (LocalDate) -> Unit, onPage: (Int) -> Unit) {
    val c = LocalNightColors.current
    val locale = currentLocale()
    val start = ui.gridStart
    Panel(padding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onPage(ui.page - 1) }, enabled = ui.page > 0, modifier = Modifier.testTag("calPrev")) {
                Icon(AppIcons.Back, stringResource(R.string.plan_cal_prev), tint = if (ui.page > 0) c.ink else c.line)
            }
            Text(
                start?.let { monthRange(it, it.plusDays(PlanCalc.GRID_DAYS - 1L), locale) } ?: "",
                Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall,
            )
            IconButton(onClick = { onPage(ui.page + 1) }, enabled = ui.page < PlanViewModel.MAX_PAGE, modifier = Modifier.testTag("calNext")) {
                Icon(AppIcons.Chevron, stringResource(R.string.plan_cal_next), tint = if (ui.page < PlanViewModel.MAX_PAGE) c.ink else c.line)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            for (d in DayOfWeek.entries) {
                Text(
                    d.getDisplayName(TextStyle.SHORT_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) },
                    Modifier.weight(1f), textAlign = TextAlign.Center, color = c.dim, fontSize = 12.sp, maxLines = 1,
                )
            }
        }
        if (ui.calendar.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(52.dp * 6), contentAlignment = Alignment.Center) {
                if (ui.calendarLoading) CircularProgressIndicator(color = c.accent) else Muted(stringResource(R.string.plan_calc_failed))
            }
        } else {
            Column(Modifier.testTag("calendar")) {
                for (week in ui.calendar.chunked(7)) {
                    Row(Modifier.fillMaxWidth()) {
                        for (n in week) DayCell(n, fmt, ui.tonightDate, Modifier.weight(1f)) { onDay(n.night.eveningDate) }
                    }
                }
            }
        }
        CalendarLegend(Modifier.padding(top = 8.dp, start = 6.dp, end = 6.dp))
    }
}

/** «Декабрь 2026 – январь 2027». */
private fun monthRange(a: LocalDate, b: LocalDate, locale: Locale): String {
    val f = DateTimeFormatter.ofPattern("LLLL yyyy", locale)
    val fa = a.format(f).replaceFirstChar { it.titlecase(locale) }
    return if (a.year == b.year && a.month == b.month) fa else fa + " – " + b.format(f)
}

@Composable
private fun DayCell(n: CalendarNight, fmt: Fmt, tonight: LocalDate?, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalNightColors.current
    val date = n.night.eveningDate
    val past = tonight != null && date.isBefore(tonight)
    val isTonight = date == tonight
    val fill = c.score(n.score)
    val filled = n.hasForecast
    val ink = if (filled) c.onScore(n.score) else c.ink
    val shape = RoundedCornerShape(8.dp)
    val events = n.events.size
    val desc = buildString {
        append(fmt.weekdayDay(date)).append(": ")
        append(stringResource(if (filled) R.string.plan_cell_score else R.string.plan_cell_score_astro, n.score))
        if (events > 0) append(", ").append(pluralStringResource(R.plurals.plan_events_n, events, events))
    }
    Box(
        modifier
            .height(52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc }
            .testTag("calDay")
            .padding(2.dp)
            .alpha(if (past) 0.4f else 1f)
            .clip(shape)
            .background(if (filled) c.scoreFill(n.score) else c.panel)
            .drawBehind {
                if (!filled) {
                    // штриховка «без прогноза»: цвет оценки по астрономии
                    val step = 7.dp.toPx()
                    val w = size.width
                    val h = size.height
                    var x = -h
                    while (x < w) {
                        drawLine(fill.copy(alpha = 0.45f), Offset(x, h), Offset(x + h, 0f), strokeWidth = 1.5.dp.toPx())
                        x += step
                    }
                }
            }
            .border(if (isTonight) BorderStroke(2.dp, c.accent) else BorderStroke(1.dp, if (filled) fill else c.line), shape),
    ) {
        Text(
            date.dayOfMonth.toString(), Modifier.align(Alignment.TopStart).padding(start = 5.dp, top = 2.dp),
            color = ink, fontSize = 14.sp, fontWeight = if (isTonight) FontWeight.ExtraBold else FontWeight.SemiBold,
        )
        Text(n.score.toString(), Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 2.dp), color = ink, fontSize = 10.sp)
        if (events > 0) {
            Row(Modifier.align(Alignment.BottomStart).padding(start = 5.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                n.events.sortedByDescending { it.importance }.take(3).forEach { e ->
                    Box(Modifier.size(5.dp).clip(CircleShape).background(if (filled) ink else if (e.importance >= 3) c.accent else c.dim))
                }
            }
        }
    }
}

@Composable
private fun CalendarLegend(modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (s in intArrayOf(80, 55, 30, 0)) Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(c.scoreFill(s)).border(1.dp, c.score(s), RoundedCornerShape(3.dp)))
            Muted(stringResource(R.string.plan_legend_score))
        }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).border(1.dp, c.dim, RoundedCornerShape(3.dp))
                    .drawBehind { drawLine(c.dim, Offset(0f, size.height), Offset(size.width, 0f), 1.dp.toPx()) },
            )
            Muted(stringResource(R.string.plan_legend_no_forecast), Modifier.padding(start = 6.dp))
        }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.padding(horizontal = 3.dp).size(6.dp).clip(CircleShape).background(c.accent))
            Muted(stringResource(R.string.plan_legend_event), Modifier.padding(start = 6.dp))
        }
    }
}

// ---------- события ----------

@Composable
internal fun EventsPanel(events: List<SkyEvent>, fmt: Fmt, loading: Boolean = false) {
    val c = LocalNightColors.current
    Panel {
        when {
            loading -> Muted(stringResource(R.string.plan_calculating))
            events.isEmpty() -> Muted(stringResource(R.string.plan_events_none))
        }
        events.forEachIndexed { i, e ->
            Column(Modifier.padding(vertical = 6.dp).testTag("event")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(fmt.weekdayDay(e.time), color = c.dim, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    Text(fmt.time(e.time), color = c.dim, style = MaterialTheme.typography.labelMedium)
                }
                Text(e.title, color = if (e.importance >= 3) c.accent else c.ink, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                if (e.detail.isNotBlank()) Muted(e.detail, maxLines = 4)
            }
            if (i < events.lastIndex) androidx.compose.material3.HorizontalDivider(color = c.line)
        }
    }
}
