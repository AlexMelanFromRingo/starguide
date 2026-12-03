package starguide.app.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import starguide.app.AppContainer
import starguide.app.data.CameraHardware
import starguide.app.data.CameraLenses
import starguide.app.data.Settings
import starguide.app.data.WeatherState
import starguide.app.data.forecastOrCached
import starguide.app.data.matches
import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalStats
import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.plan.CalendarNight
import starguide.core.plan.Ics
import starguide.core.plan.Night
import starguide.core.plan.ScoreWindow
import starguide.core.plan.Scoring
import starguide.core.plan.ShootingCalendar
import starguide.core.plan.Target
import starguide.core.sky.GeoLocation
import starguide.core.weather.Forecast
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

/**
 * Состояние экрана «План». [tonight] — ближайшая (или текущая) ночь, [windows] — ясные окна ближайших трёх ночей,
 * [calendar] — 42 ночи сетки «Пн–Вс» с [gridStart]; [zone] — пояс места, в котором показывается время.
 */
data class PlanUi(
    val tonight: CalendarNight? = null,
    val windows: List<ScoreWindow> = emptyList(),
    val calendar: List<CalendarNight> = emptyList(),
    val weather: WeatherState = WeatherState.Idle,
    val needPlace: Boolean = false,
    val zone: ZoneId = ZoneId.systemDefault(),
    /** Настройки прочитаны (до этого неизвестно, задано ли место). */
    val settingsLoaded: Boolean = false,
    val calendarLoading: Boolean = true,
    val refreshing: Boolean = false,
    val tonightDate: LocalDate? = null,
    val gridStart: LocalDate? = null,
    val page: Int = 0,
    val minScore: Int = 60,
    val now: Instant = Instant.EPOCH,
    /** Расчёт упал (не должен, но экран не должен и падать). */
    val failed: Boolean = false,
)

/** Экспорт .ics: текст и число ночей в нём. */
data class IcsExport(val text: String, val nights: Int)

class PlanViewModel(
    private val container: AppContainer,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _ui = MutableStateFlow(PlanUi())
    val ui: StateFlow<PlanUi> = _ui.asStateFlow()

    private val source = PlanSource(container, viewModelScope)
    private val page = MutableStateFlow(0)
    private val tick = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            container.weather.state.collect { w -> _ui.update { it.copy(weather = w) } }
        }
        viewModelScope.launch {
            source.settings.collect { s -> _ui.update { it.copy(settingsLoaded = true, needPlace = s.place == null, minScore = s.notifyMinScore) } }
        }
        viewModelScope.launch {
            source.settings.map { it.place?.location }.distinctUntilChanged().collectLatest { loc ->
                if (loc != null) container.weather.refresh(loc)
            }
        }
        viewModelScope.launch { source.storeZoneFromForecast() }
        viewModelScope.launch {
            combine(source.inputs, page, tick) { i, p, _ -> i to p }.collectLatest { (i, p) -> recompute(i, p) }
        }
    }

    /** Язык интерфейса изменился: строки `core` внутри ночей нужно пересобрать. */
    fun setLanguage(lang: Lang) {
        source.lang.value = lang
    }

    /** Экран снова виден: обновить «сегодня» и устаревший прогноз. */
    fun onStart() {
        tick.update { it + 1 }
        val loc = container.settings.settings.value.place?.location ?: return
        viewModelScope.launch { container.weather.refresh(loc) }
    }

    /** Обновить прогноз принудительно (кнопка или жест). */
    fun refresh() {
        val loc = container.settings.settings.value.place?.location ?: return
        if (_ui.value.refreshing) return
        _ui.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                container.weather.refresh(loc, force = true)
            } finally {
                _ui.update { it.copy(refreshing = false) }
            }
        }
    }

    /** Страница календаря: 0 — шесть недель с текущей, далее по шесть недель вперёд. */
    fun showPage(p: Int) {
        page.value = p.coerceIn(0, MAX_PAGE)
    }

    /** Хорошие ночи видимого периода (не раньше сегодняшней) в формате iCalendar. Вызывать из корутины. */
    suspend fun icsExport(): IcsExport? {
        val u = _ui.value
        val tonight = u.tonightDate ?: return null
        return withContext(compute) { PlanCalc.ics(u.calendar, tonight, u.zone, u.minScore, container.clock.now()) }
    }

    private suspend fun recompute(i: PlanInputs?, p: Int) {
        if (i == null) {
            _ui.update { it.copy(tonight = null, windows = emptyList(), calendar = emptyList(), calendarLoading = false, tonightDate = null, gridStart = null) }
            return
        }
        try {
            val now = container.clock.now()
            val tonightDate = withContext(compute) { PlanCalc.tonightDate(i.location, i.zone, now) }
            val start = PlanCalc.gridStart(tonightDate, p)
            val sameGrid = _ui.value.gridStart == start && _ui.value.zone == i.zone
            _ui.update {
                it.copy(
                    zone = i.zone, now = now, tonightDate = tonightDate, gridStart = start, page = p, calendarLoading = true, failed = false,
                    calendar = if (sameGrid) it.calendar else emptyList(),
                    tonight = if (it.tonightDate == tonightDate && it.zone == i.zone) it.tonight else null,
                )
            }
            val first = PlanCalc.cached(i, container.catalog, tonightDate, FIRST_DAYS)
                ?: withContext(compute) { PlanCalc.nights(i, container.catalog, tonightDate, FIRST_DAYS) }
            _ui.update { it.copy(tonight = first.firstOrNull(), windows = PlanCalc.upcomingWindows(first, now)) }

            val cached = PlanCalc.cached(i, container.catalog, start, PlanCalc.GRID_DAYS)
            val cal = if (cached != null) {
                cached
            } else {
                // Входы при запуске меняются пачкой (настройки, журнал, кэш погоды): тяжёлый расчёт не начинаем, пока не утихнет.
                delay(SETTLE_MS)
                withContext(compute) { PlanCalc.nights(i, container.catalog, start, PlanCalc.GRID_DAYS) }
            }
            _ui.update { it.copy(calendar = cal, calendarLoading = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(calendarLoading = false, failed = true) }
        }
    }

    companion object {
        const val MAX_PAGE = 8
        private const val FIRST_DAYS = 3
        private const val SETTLE_MS = 150L
    }
}

/** Состояние карточки ночи. */
data class NightUi(
    val night: CalendarNight? = null,
    val zone: ZoneId = ZoneId.systemDefault(),
    val weather: WeatherState = WeatherState.Idle,
    val needPlace: Boolean = false,
    val loading: Boolean = true,
    val tonightDate: LocalDate? = null,
    val minScore: Int = 60,
    val now: Instant = Instant.EPOCH,
)

/** Карточка ночи [date]: берёт ночь из кэша календаря или считает одну. */
class NightViewModel(
    private val container: AppContainer,
    private val date: LocalDate,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _ui = MutableStateFlow(NightUi())
    val ui: StateFlow<NightUi> = _ui.asStateFlow()
    private val source = PlanSource(container, viewModelScope)
    private var inputs: PlanInputs? = null

    init {
        viewModelScope.launch { container.weather.state.collect { w -> _ui.update { it.copy(weather = w) } } }
        viewModelScope.launch { source.settings.collect { s -> _ui.update { it.copy(minScore = s.notifyMinScore) } } }
        viewModelScope.launch {
            source.inputs.collectLatest { i ->
                inputs = i
                if (i == null) {
                    _ui.update { it.copy(needPlace = true, loading = false, night = null) }
                    return@collectLatest
                }
                val now = container.clock.now()
                _ui.update { it.copy(needPlace = false, zone = i.zone, now = now) }
                val night = try {
                    PlanCalc.findCached(i, container.catalog, date)
                        ?: withContext(compute) { PlanCalc.nights(i, container.catalog, date, 1).firstOrNull() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val tonight = withContext(compute) { PlanCalc.tonightDate(i.location, i.zone, now) }
                _ui.update { it.copy(night = night, loading = false, tonightDate = tonight) }
            }
        }
    }

    fun setLanguage(lang: Lang) {
        source.lang.value = lang
    }

    /** Хорошие ночи шестинедельного периода, в который попадает эта ночь (не раньше сегодняшней). */
    suspend fun icsExport(): IcsExport? {
        val i = inputs ?: return null
        val now = container.clock.now()
        return withContext(compute) {
            val tonight = PlanCalc.tonightDate(i.location, i.zone, now)
            val monday = PlanCalc.gridStart(tonight, 0)
            val page = (ChronoUnit.DAYS.between(monday, date) / PlanCalc.GRID_DAYS).toInt().coerceIn(0, PlanViewModel.MAX_PAGE)
            val nights = PlanCalc.nights(i, container.catalog, PlanCalc.gridStart(tonight, page), PlanCalc.GRID_DAYS)
            PlanCalc.ics(nights, tonight, i.zone, _ui.value.minScore, now)
        }
    }
}

/** Всё, от чего зависит расчёт календаря. */
internal data class PlanInputs(
    val location: GeoLocation,
    val zone: ZoneId,
    val forecast: Forecast?,
    val shotIds: Set<String>,
    val lenses: List<CameraLens>,
    val sky: SkyBrightness,
    val lang: Lang,
)

/** Засветка по Бортлю → ближайшая ступень [SkyBrightness]. */
internal fun skyBrightnessOf(bortle: Int): SkyBrightness = SkyBrightness.entries.minBy { abs(it.bortle - bortle) }

/** Источники входов расчёта для экранов плана. */
internal class PlanSource(private val container: AppContainer, scope: CoroutineScope) {
    val lang = MutableStateFlow(L10n.lang)
    private val hardware = MutableStateFlow<List<CameraHardware>?>(null)

    init {
        scope.launch {
            hardware.value = try {
                container.cameraHardware.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    val settings: Flow<Settings> = container.settings.settings.filter { it.loaded }

    /** Последний известный прогноз: при загрузке нового прежний остаётся (место проверяется отдельно). */
    private val forecast: Flow<Forecast?> = container.weather.state
        .scan<WeatherState, Forecast?>(null) { prev, s -> s.forecastOrCached ?: prev }
        .distinctUntilChanged { a, b -> a === b }

    /** Снятые цели — после чтения журнала с диска (иначе первый расчёт пришлось бы повторять). */
    private val shotIds: Flow<Set<String>> = flow {
        withTimeoutOrNull(1_500) { container.journal.loaded.first { it } }
        emitAll(container.journal.entries.map { JournalStats.shotIds(it) })
    }.distinctUntilChanged()

    /** null — место не задано. */
    val inputs: Flow<PlanInputs?> = combine(
        settings.map { it.place to it.skyBortle }.distinctUntilChanged(),
        forecast,
        shotIds,
        hardware.filterNotNull(),
        lang,
    ) { (place, bortle), fc, shot, hw, lang ->
        if (place == null) {
            null
        } else {
            val loc = place.location
            val f = fc?.takeIf { it.matches(loc) }
            val zone = place.zoneId?.let(::zoneOrNull) ?: f?.timezone?.let(::zoneOrNull) ?: ZoneId.systemDefault()
            // ошибка в описании камер не должна обрывать поток входов (и весь экран): тогда — пресеты
            val lenses = runCatching { CameraLenses.lenses(hw) }.getOrDefault(emptyList()).ifEmpty { CameraLens.FALLBACK }
            PlanInputs(loc, zone, f, shot, lenses, skyBrightnessOf(bortle), lang)
        }
    }.distinctUntilChanged()

    /** Пояс места приходит от Open-Meteo: сохраняем его в настройках, если он новый. */
    suspend fun storeZoneFromForecast() {
        container.weather.state.collect { w ->
            val f = (w as? WeatherState.Ready)?.forecast ?: return@collect
            val tz = f.timezone?.takeIf { zoneOrNull(it) != null } ?: return@collect
            val place = container.settings.settings.value.place ?: return@collect
            if (place.zoneId == tz || !f.matches(place.location)) return@collect
            container.settings.update { s ->
                val p = s.place
                if (p != null && p.zoneId != tz && f.matches(p.location)) s.copy(place = p.copy(zoneId = tz)) else s
            }
        }
    }
}

internal fun zoneOrNull(id: String): ZoneId? = try {
    ZoneId.of(id)
} catch (e: Exception) {
    null
}

/** Расчёт календаря с кэшем на процесс: ключ — место, пояс, прогноз (момент загрузки), язык, снятые цели, объективы, засветка. */
internal object PlanCalc {
    const val GRID_DAYS = 42
    const val TOP_N = 5
    private const val MAX_ENTRIES = 8

    private data class Key(
        val loc: GeoLocation,
        val zone: ZoneId,
        val fetchedAt: Instant?,
        val fcLat: Double?,
        val fcLon: Double?,
        val shot: Set<String>,
        val lenses: List<CameraLens>,
        val sky: SkyBrightness,
        val lang: Lang,
        val catalog: Int,
    )

    private data class Range(val key: Key, val start: LocalDate, val days: Int)

    private val cache = object : LinkedHashMap<Range, List<CalendarNight>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Range, List<CalendarNight>>?) = size > MAX_ENTRIES
    }

    @Volatile
    private var targets: Pair<Catalog, List<Target>>? = null

    /** Ключ — с языком входов [PlanInputs.lang]: расчёт идёт под ним же ([L10n.pinned]), а не под текущим общим языком. */
    private fun key(i: PlanInputs, catalog: Catalog) = Key(
        i.location, i.zone, i.forecast?.fetchedAt, i.forecast?.latDeg, i.forecast?.lonDeg,
        i.shotIds, i.lenses, i.sky, i.lang, System.identityHashCode(catalog),
    )

    private fun targetsOf(catalog: Catalog): List<Target> {
        targets?.let { (c, t) -> if (c === catalog) return t }
        return Target.all(catalog).also { targets = catalog to it }
    }

    /** Для тестов. */
    fun clearCache() = synchronized(cache) { cache.clear() }

    fun cached(i: PlanInputs, catalog: Catalog, start: LocalDate, days: Int): List<CalendarNight>? =
        synchronized(cache) { cache[Range(key(i, catalog), start, days)] }

    /** Ночь [date] из любого кэшированного периода с теми же входами. */
    fun findCached(i: PlanInputs, catalog: Catalog, date: LocalDate): CalendarNight? {
        val k = key(i, catalog)
        return synchronized(cache) {
            cache.entries.firstNotNullOfOrNull { (r, nights) ->
                if (r.key == k && !date.isBefore(r.start) && date.isBefore(r.start.plusDays(r.days.toLong()))) nights.firstOrNull { it.night.eveningDate == date } else null
            }
        }
    }

    /** [days] ночей с вечера [start]. Тяжёлая работа — вызывать вне главного потока. */
    fun nights(i: PlanInputs, catalog: Catalog, start: LocalDate, days: Int): List<CalendarNight> {
        val r = Range(key(i, catalog), start, days)
        synchronized(cache) { cache[r] }?.let { return it }
        // язык закреплён за потоком расчёта: смена языка интерфейса посреди расчёта не смешает языки в кэше
        val nights = L10n.pinned(i.lang) {
            ShootingCalendar.build(i.location, i.zone, start, days, i.forecast, targetsOf(catalog), i.lenses, i.sky, i.shotIds, topN = TOP_N)
        }
        synchronized(cache) { cache[r] = nights }
        return nights
    }

    /** Вечер ближайшей ночи: текущая ночь, а после восхода — следующая. */
    fun tonightDate(loc: GeoLocation, zone: ZoneId, now: Instant): LocalDate = Night.tonightDate(loc, now, zone)

    /** Понедельник недели, в которой [tonight], плюс [page] раз по шесть недель. */
    fun gridStart(tonight: LocalDate, page: Int): LocalDate =
        tonight.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusDays(GRID_DAYS.toLong() * page)

    /** Ясные окна (оценка ≥ 45) из ночей [nights], которые ещё не закончились, по времени. */
    fun upcomingWindows(nights: List<CalendarNight>, now: Instant): List<ScoreWindow> =
        nights.flatMap { Scoring.windows(it.hourly) }.filter { it.end > now }.sortedBy { it.start }

    fun ics(nights: List<CalendarNight>, tonight: LocalDate, zone: ZoneId, minScore: Int, now: Instant): IcsExport {
        val upcoming = nights.filter { !it.night.eveningDate.isBefore(tonight) }
        return IcsExport(Ics.export(upcoming, zone, minScore, now), upcoming.count { it.score >= minScore })
    }
}
