package starguide.app.atlas

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import starguide.app.data.Clock
import starguide.app.data.Place
import starguide.app.data.Settings
import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalStats
import starguide.core.optics.CameraLens
import starguide.core.optics.ExposureAdvisor
import starguide.core.plan.Night
import starguide.core.plan.NightBounds
import starguide.core.plan.Visibility
import starguide.core.plan.VisibilityCalc
import starguide.core.sky.SkyModel
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

data class AtlasFilters(val visibleTonight: Boolean = false, val notShot: Boolean = false, val fitsFrame: Boolean = false)

/**
 * Строка списка. [altDeg]/[azDeg] — положение сейчас (null — место не задано), [mag] — блеск (у планет — на сейчас),
 * [vis] — видимость этой ночью без кривой (null — ещё считается или место не задано), [shot] — есть в журнале.
 */
data class AtlasRow(
    val item: AtlasItem,
    val altDeg: Double?,
    val azDeg: Double?,
    val mag: Double?,
    val vis: Visibility?,
    val shot: Boolean,
)

data class AtlasUi(
    val loaded: Boolean = false,
    val category: AtlasCategory = AtlasCategory.MESSIER,
    /** Поиск по всему каталогу активен (вкладки не применяются). */
    val searching: Boolean = false,
    val filters: AtlasFilters = AtlasFilters(),
    val rows: List<AtlasRow> = emptyList(),
    /** Число объектов до фильтров. */
    val total: Int = 0,
    val place: Place? = null,
    val zone: ZoneId = ZoneId.systemDefault(),
    /** Сколько объектов списка ещё ждут расчёта видимости. */
    val pendingVisibility: Int = 0,
    /** Объектив для фильтра «влезает в кадр». */
    val lens: CameraLens? = null,
)

/**
 * Атлас: вкладки, поиск по каталогу (с задержкой 150 мс, вне главного потока), фильтры «видно сегодня»,
 * «не снято», «влезает в кадр». Видимость объектов считается в фоне и кешируется для пары (место, дата вечера);
 * строки показываются сразу и дополняются по мере расчёта.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AtlasViewModel(
    private val catalog: Catalog,
    private val settings: StateFlow<Settings>,
    journal: StateFlow<List<JournalEntry>>,
    private val clock: Clock,
    private val lenses: suspend () -> List<CameraLens>,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val debounceMs: Long = 150,
) : ViewModel() {
    private val category = MutableStateFlow(AtlasCategory.MESSIER)
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()
    private val filters = MutableStateFlow(AtlasFilters())
    private val lang = MutableStateFlow(L10n.lang)
    private val now = MutableStateFlow(clock.now())
    private val allLenses = MutableStateFlow<List<CameraLens>>(emptyList())

    /** Видимость текущей ночи по id; ключ кеша — место и дата вечера. */
    private val visCache = ConcurrentHashMap<String, Visibility>()
    private var visKey: String? = null
    private val visMap = MutableStateFlow<Map<String, Visibility>>(emptyMap())

    private class ItemsState(val items: List<AtlasItem>, val searching: Boolean)

    private class Pos(val altDeg: Double?, val azDeg: Double?, val mag: Double?)

    private class NightCtx(val key: String, val sky: SkyModel, val night: NightBounds)

    private val place: Flow<Place?> = settings.map { it.place }.distinctUntilChanged()

    /** Список до фильтров: результаты поиска (с задержкой) или вкладка. */
    private val items: StateFlow<ItemsState?> = combine(category, _query, lang) { c, q, _ -> c to q.trim() }
        .transformLatest { (c, q) ->
            if (q.isEmpty()) {
                emit(ItemsState(withContext(compute) { AtlasCatalog.items(catalog, c) }, searching = false))
            } else {
                delay(debounceMs)
                emit(ItemsState(withContext(compute) { AtlasCatalog.search(catalog, q) }, searching = true))
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Ночь для расчёта видимости: меняется при смене места или даты вечера. */
    private val nightCtx: StateFlow<NightCtx?> = combine(place, now) { p, t ->
        p?.let { Triple(it, it.zone(), Night.tonightDate(it.location, t, it.zone())) }
    }
        .distinctUntilChanged()
        .mapLatest { key ->
            key?.let { (p, zone, evening) ->
                withContext(compute) { NightCtx(cacheKey(p, evening), SkyModel(p.location), Night.bounds(p.location, evening, zone)) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Положение объектов списка сейчас (если место задано) и блеск планет (всегда). */
    private val positions: StateFlow<Map<String, Pos>> = combine(items, place, now) { i, p, t -> Triple(i, p, t) }
        .mapLatest { (state, p, t) ->
            if (state == null) {
                emptyMap()
            } else {
                withContext(compute) {
                    val sky = p?.let { SkyModel(it.location) }
                    val frame = sky?.frame(t)
                    state.items.mapNotNull { item ->
                        val aa = if (sky != null && frame != null) AtlasSky.altAz(sky, item, t, frame) else null
                        val mag = item.body?.let { AtlasSky.bodyLight(it, t)?.first }
                        if (aa == null && mag == null) null else item.id to Pos(aa?.first, aa?.second, mag)
                    }.toMap()
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val shotIds: StateFlow<Set<String>> = journal
        .map { entries -> AtlasCatalog.canonicalIds(catalog, JournalStats.shotIds(entries)) }
        .flowOn(compute)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val lens: StateFlow<CameraLens?> = combine(allLenses, settings.map { it.captureLensId }.distinctUntilChanged()) { list, id ->
        if (list.isEmpty()) null else list.firstOrNull { it.id == id } ?: ExposureAdvisor.bestLens(list, null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val ui: StateFlow<AtlasUi> = combine(
        combine(items, filters, category, ::Triple),
        combine(visMap, positions, shotIds, ::Triple),
        combine(lens, place) { l, p -> l to p },
    ) { (state, f, cat), (vis, pos, shot), (l, p) -> build(state, f, cat, vis, pos, shot, l, p) }
        .flowOn(compute)
        .stateIn(viewModelScope, SharingStarted.Eagerly, AtlasUi())

    init {
        viewModelScope.launch {
            allLenses.value = runCatching { lenses() }.getOrDefault(emptyList()).ifEmpty { CameraLens.FALLBACK }
        }
        viewModelScope.launch {
            combine(items, nightCtx) { i, n -> i to n }.collectLatest { (state, ctx) ->
                if (ctx == null) {
                    visKey = null
                    visCache.clear()
                    visMap.value = emptyMap()
                    return@collectLatest
                }
                if (ctx.key != visKey) {
                    visKey = ctx.key
                    visCache.clear()
                    visMap.value = emptyMap()
                }
                val missing = state?.items.orEmpty().filterNot { visCache.containsKey(it.id) }
                if (missing.isEmpty()) return@collectLatest
                withContext(compute) {
                    var n = 0
                    for (item in missing) {
                        ensureActive()
                        visCache[item.id] = visibility(ctx, item)
                        if (++n % BATCH == 0) visMap.value = HashMap(visCache)
                    }
                }
                visMap.value = HashMap(visCache)
            }
        }
    }

    fun selectCategory(c: AtlasCategory) {
        category.value = c
    }

    fun onQuery(q: String) {
        _query.value = q
    }

    fun toggleVisibleTonight() = filters.update { it.copy(visibleTonight = !it.visibleTonight) }

    fun toggleNotShot() = filters.update { it.copy(notShot = !it.notShot) }

    fun toggleFitsFrame() = filters.update { it.copy(fitsFrame = !it.fitsFrame) }

    /** Обновить «сейчас» (вызывает экран раз в минуту, пока виден). */
    fun refreshNow() {
        now.value = clock.now()
    }

    /** Язык интерфейса сменился — пересобрать списки (сортировка по названию). */
    fun onLanguage(l: Lang) {
        lang.value = l
    }

    private fun visibility(ctx: NightCtx, item: AtlasItem): Visibility = try {
        VisibilityCalc.compute(ctx.sky, item.target, ctx.night, MIN_ALT_DEG, STEP_MIN).copy(curve = emptyList())
    } catch (e: Exception) {
        Visibility(item.id, null, null, null, Double.NaN, Double.NaN, null, null, null, null, emptyList())
    }

    private fun build(
        state: ItemsState?,
        f: AtlasFilters,
        cat: AtlasCategory,
        vis: Map<String, Visibility>,
        pos: Map<String, Pos>,
        shot: Set<String>,
        lens: CameraLens?,
        place: Place?,
    ): AtlasUi {
        if (state == null) return AtlasUi(category = cat, filters = f, place = place, zone = place?.zone() ?: ZoneId.systemDefault(), lens = lens)
        val hasPlace = place != null
        val rows = ArrayList<AtlasRow>(state.items.size)
        var pending = 0
        for (item in state.items) {
            val v = if (hasPlace) vis[item.id] else null
            if (hasPlace && v == null) pending++
            if (f.notShot && item.id in shot) continue
            if (f.visibleTonight && hasPlace && v?.windowStart == null) continue
            if (f.fitsFrame && lens != null && !AtlasSky.fits(catalog, lens, item)) continue
            val p = pos[item.id]
            rows += AtlasRow(item, p?.altDeg, p?.azDeg, p?.mag ?: item.catalogMag, v, item.id in shot)
        }
        return AtlasUi(
            loaded = true, category = cat, searching = state.searching, filters = f, rows = rows, total = state.items.size,
            place = place, zone = place?.zone() ?: ZoneId.systemDefault(), pendingVisibility = pending, lens = lens,
        )
    }

    companion object {
        /** Порог высоты для окна съёмки, как у планировщика. */
        const val MIN_ALT_DEG = 25.0
        const val STEP_MIN = 10L
        private const val BATCH = 12

        private fun cacheKey(p: Place, evening: LocalDate) =
            "${p.location.latDeg},${p.location.lonDeg},${p.location.heightM},${p.zone().id},$evening"
    }
}
