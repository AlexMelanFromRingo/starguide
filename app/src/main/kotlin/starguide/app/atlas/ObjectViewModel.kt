package starguide.app.atlas

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import starguide.app.data.Clock
import starguide.app.data.Place
import starguide.app.data.Settings
import starguide.core.catalog.Catalog
import starguide.core.catalog.CatalogHit
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalEntry
import starguide.core.optics.CameraLens
import starguide.core.optics.ExposureAdvisor
import starguide.core.optics.ExposurePlan
import starguide.core.optics.Framing
import starguide.core.optics.SkyBrightness
import starguide.core.plan.Night
import starguide.core.plan.NightBounds
import starguide.core.plan.Target
import starguide.core.plan.Visibility
import starguide.core.plan.VisibilityCalc
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/** Видимость объекта этой ночью: кривая высоты, Луна и Солнце в те же моменты (для графика). */
data class ObjectTonight(
    val night: NightBounds,
    val vis: Visibility,
    val moonCurve: List<Pair<Instant, Double>>,
    val sunCurve: List<Pair<Instant, Double>>,
    val moonIllumination: Double,
)

/** Положение сейчас; у тел — ещё блеск и освещённая доля диска. */
data class ObjectNow(val altDeg: Double?, val azDeg: Double?, val mag: Double?, val illumination: Double?, val moonPhaseDeg: Double?)

/** Хорошая ночь: вечер [evening], промежуток [start]…[end], наибольшая высота в нём. */
data class BestNight(val evening: LocalDate, val start: Instant, val end: Instant, val maxAltDeg: Double) {
    val duration: Duration get() = Duration.between(start, end)
}

/** Рекомендуемый объектив и настройки; [plan] = null у Луны и Солнца (выдержки по NPF к ним не подходят). */
data class LensAdvice(val lens: CameraLens, val plan: ExposurePlan?, val framing: Framing?, val sky: SkyBrightness, val bortle: Int)

data class ObjectUi(
    val item: AtlasItem?,
    val place: Place? = null,
    val zone: ZoneId = ZoneId.systemDefault(),
    val now: Instant = Instant.EPOCH,
    val position: ObjectNow? = null,
    val tonightLoading: Boolean = false,
    val tonight: ObjectTonight? = null,
    /** null — считается (или место не задано: см. [place]). */
    val bestNights: BestNightsResult? = null,
    val lens: LensAdvice? = null,
    val entries: List<JournalEntry> = emptyList(),
    /** Для созвездий: объекты каталога и яркие звёзды в нём. */
    val conDsos: List<AtlasItem> = emptyList(),
    val conStars: List<AtlasItem> = emptyList(),
    val extentDeg: Double? = null,
)

/**
 * Карточка объекта: видимость этой ночью, кривая высоты с Луной и сумерками, совет по объективу,
 * лучшие ночи на 30 дней вперёд, записи журнала. Всё тяжёлое — вне главного потока.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObjectViewModel(
    id: String,
    private val catalog: Catalog,
    settings: StateFlow<Settings>,
    journal: StateFlow<List<JournalEntry>>,
    private val clock: Clock,
    private val lenses: suspend () -> List<CameraLens>,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    val item: AtlasItem? = catalog.hit(id)?.let(::AtlasItem)
    private val lang = MutableStateFlow(L10n.lang)
    private val now = MutableStateFlow(clock.now())
    private val allLenses = MutableStateFlow<List<CameraLens>?>(null)
    private val place: Flow<Place?> = settings.map { it.place }.distinctUntilChanged()

    private class Tonight(val loading: Boolean, val data: ObjectTonight?)

    private val evening: Flow<Pair<Place, LocalDate>?> =
        combine(place, now) { p, t -> p?.let { it to Night.tonightDate(it.location, t, it.zone()) } }.distinctUntilChanged()

    private val tonight: StateFlow<Tonight> = evening.transformLatest { pe ->
        val obj = item
        if (pe == null || obj == null) {
            emit(Tonight(false, null))
        } else {
            emit(Tonight(true, null))
            emit(Tonight(false, withContext(compute) { runCatching { tonight(obj, pe.first, pe.second) }.getOrNull() }))
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Tonight(item != null, null))

    private val bestNights: StateFlow<BestNightsResult?> = evening.transformLatest { pe ->
        val obj = item
        emit(null)
        if (pe != null && obj != null && obj.kind != AtlasKind.MOON && obj.kind != AtlasKind.SUN) {
            emit(withContext(compute) { BestNights.find(obj.target, pe.first.location, pe.first.zone(), pe.second) })
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val position: StateFlow<ObjectNow?> = combine(place, now) { p, t -> p to t }
        .mapLatest { (p, t) ->
            val obj = item ?: return@mapLatest null
            withContext(compute) {
                val sky = p?.let { place -> SkyModel(place.location) }
                val aa = sky?.let { s -> AtlasSky.altAz(s, obj, t) }
                val light = obj.body?.let { b -> AtlasSky.bodyLight(b, t) }
                val phase = if (obj.kind == AtlasKind.MOON) SkyModel(p?.location ?: GeoLocation(0.0, 0.0)).moonPhaseDeg(t) else null
                ObjectNow(aa?.first, aa?.second, light?.first ?: obj.catalogMag, light?.second, phase)
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val lensAdvice: StateFlow<LensAdvice?> = combine(allLenses, settings.map { it.skyBortle }.distinctUntilChanged(), lang) { l, b, _ -> l to b }
        .mapLatest { (l, b) ->
            val obj = item
            if (l.isNullOrEmpty() || obj == null) null else withContext(compute) { advise(obj, l, b) }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val entries: StateFlow<List<JournalEntry>> = journal
        .map { list -> item?.let { obj -> list.filter { e -> e.targetIds.any { t -> AtlasCatalog.canonicalId(catalog, t) == obj.id } } }.orEmpty() }
        .flowOn(compute)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private class Related(val dsos: List<AtlasItem>, val stars: List<AtlasItem>, val extent: Double?)

    private val related = MutableStateFlow(Related(emptyList(), emptyList(), null))

    val ui: StateFlow<ObjectUi> = combine(
        combine(settings.map { it.place }.distinctUntilChanged(), now, position, ::Triple),
        combine(tonight, bestNights, lensAdvice, ::Triple),
        combine(entries, related) { e, r -> e to r },
    ) { (p, t, pos), (ton, best, lens), (e, rel) ->
        ObjectUi(
            item = item, place = p, zone = p?.zone() ?: ZoneId.systemDefault(), now = t, position = pos,
            tonightLoading = ton.loading, tonight = ton.data, bestNights = best, lens = lens, entries = e,
            conDsos = rel.dsos, conStars = rel.stars, extentDeg = rel.extent,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ObjectUi(item = item, now = clock.now()))

    init {
        viewModelScope.launch {
            allLenses.value = runCatching { lenses() }.getOrDefault(emptyList()).ifEmpty { CameraLens.FALLBACK }
        }
        val con = item?.constellation
        if (con != null) {
            viewModelScope.launch {
                related.value = withContext(compute) {
                    val dsos = catalog.dsos.filter { it.con.equals(con.abbr, ignoreCase = true) }
                        .sortedWith(compareBy({ it.messier ?: Int.MAX_VALUE }, { it.mag ?: 99.0 }))
                        .map { AtlasItem(CatalogHit.DsoHit(it)) }
                    val stars = catalog.stars.filter { it.con.equals(con.abbr, ignoreCase = true) }.sortedBy { it.mag }.take(8)
                        .map { AtlasItem(CatalogHit.StarHit(it)) }
                    Related(dsos, stars, AtlasSky.constellationExtentDeg(catalog, con))
                }
            }
        }
    }

    /** Обновить «сейчас» (экран вызывает раз в минуту, пока виден). */
    fun refreshNow() {
        now.value = clock.now()
    }

    fun onLanguage(l: Lang) {
        lang.value = l
    }

    private fun tonight(item: AtlasItem, p: Place, evening: LocalDate): ObjectTonight {
        val sky = SkyModel(p.location)
        val night = Night.bounds(p.location, evening, p.zone())
        val vis = VisibilityCalc.compute(sky, item.target, night, AtlasViewModel.MIN_ALT_DEG, CURVE_STEP_MIN)
        val times = vis.curve.map { it.first }
        val moon = if (item.kind == AtlasKind.MOON) emptyList() else times.map { it to sky.body(Body.MOON, it).altDeg }
        val sun = times.map { it to sky.sunAltDeg(it) }
        val at = vis.best ?: times.getOrNull(times.size / 2) ?: night.windowStart
        return ObjectTonight(night, vis, moon, sun, sky.moonIllumination(at).coerceIn(0.0, 1.0))
    }

    private fun advise(item: AtlasItem, lenses: List<CameraLens>, bortle: Int): LensAdvice {
        val sky = SkyBrightness.entries.minBy { abs(it.bortle - bortle) }
        val subject = AtlasSky.framingSubject(catalog, item)
        val lens = when (item.kind) {
            AtlasKind.DSO, AtlasKind.CONSTELLATION -> ExposureAdvisor.bestLens(lenses, subject)
            // тела Солнечной системы — точки: самый длиннофокусный
            AtlasKind.PLANET, AtlasKind.MOON -> lenses.maxBy { it.equiv35mm }
            AtlasKind.STAR, AtlasKind.SUN -> ExposureAdvisor.bestLens(lenses, null)
        }
        val plan = if (item.kind == AtlasKind.MOON || item.kind == AtlasKind.SUN) {
            null
        } else {
            ExposureAdvisor.plan(lens, AtlasSky.decDeg(item, clock.now(), null), sky, PLAN_MINUTES)
        }
        return LensAdvice(lens, plan, subject?.let { ExposureAdvisor.framing(lens, it) }, sky, bortle)
    }

    companion object {
        const val CURVE_STEP_MIN = 5L
        const val PLAN_MINUTES = 10.0
    }
}

/** Найденные хорошие ночи и порог высоты, по которому они отобраны. */
data class BestNightsResult(val minAltDeg: Double, val culminationDeg: Double, val nights: List<BestNight>) {
    /** Объект здесь не поднимается до стандартных 40°, порог снижен. */
    val lowered: Boolean get() = minAltDeg < BestNights.MIN_ALT_DEG
}

/** Поиск хороших ночей: объект высоко в безлунной астрономической темноте. */
object BestNights {
    /** Стандартный порог высоты. */
    const val MIN_ALT_DEG = 40.0

    /** Если объект не поднимается до [MIN_ALT_DEG], порог — на столько ниже его кульминации, но не ниже [LOWEST_ALT_DEG]. */
    const val BELOW_CULMINATION_DEG = 5.0
    const val LOWEST_ALT_DEG = 15.0
    val MIN_DURATION: Duration = Duration.ofHours(1)

    /** Луна не мешает, если она под горизонтом или освещена меньше чем на эту долю (около новолуния). */
    const val DARK_MOON_ILLUMINATION = 0.1

    /** Высота верхней кульминации для склонения [decDeg] на широте [latDeg]. */
    fun culminationDeg(latDeg: Double, decDeg: Double): Double = 90.0 - abs(latDeg - decDeg)

    /** Порог высоты: 40°, а для объектов, которые здесь ниже, — на 5° ниже кульминации (не ниже 15°). */
    fun threshold(culminationDeg: Double): Double =
        if (culminationDeg - BELOW_CULMINATION_DEG >= MIN_ALT_DEG) MIN_ALT_DEG else maxOf(LOWEST_ALT_DEG, culminationDeg - BELOW_CULMINATION_DEG)

    /**
     * Перебор [days] вечеров начиная с [firstEvening]: для каждого — [VisibilityCalc] (высота по времени),
     * освещённость Луны и её высота; берётся самый длинный промежуток, когда объект выше порога [threshold] при Солнце
     * ниже −18° и без Луны. Ночи с промежутком от часа — кандидаты; возвращаются до [limit] лучших
     * (по длительности, затем по высоте) в порядке дат.
     */
    fun find(target: Target, loc: GeoLocation, zone: ZoneId, firstEvening: LocalDate, days: Int = 30, limit: Int = 5): BestNightsResult {
        val sky = SkyModel(loc)
        val dec = when (target) {
            is Target.Dso -> target.dso.decDeg
            is Target.Planet -> sky.body(target.body, firstEvening.plusDays(days / 2L).atStartOfDay(zone).toInstant()).decDeg
        }
        val culmination = culminationDeg(loc.latDeg, dec)
        val minAlt = threshold(culmination)
        val found = ArrayList<BestNight>()
        if (culmination >= LOWEST_ALT_DEG) {
            for (i in 0 until days) {
                val d = firstEvening.plusDays(i.toLong())
                night(sky, target, Night.bounds(loc, d, zone), minAlt)?.let(found::add)
            }
        }
        val nights = found.sortedWith(compareByDescending<BestNight> { it.duration }.thenByDescending { it.maxAltDeg })
            .take(limit)
            .sortedBy { it.evening }
        return BestNightsResult(minAlt, culmination, nights)
    }

    internal fun night(sky: SkyModel, target: Target, night: NightBounds, minAltDeg: Double): BestNight? {
        // настоящая астрономическая темнота, в т. ч. круглосуточная в полярную ночь (сумерек там нет)
        val (dusk, dawn) = night.astroDark ?: return null
        val vis = runCatching { VisibilityCalc.compute(sky, target, night, minAltDeg, 10) }.getOrNull() ?: return null
        val illum = sky.moonIllumination(dusk.plus(Duration.between(dusk, dawn).dividedBy(2)))
        val moonFree: (Instant) -> Boolean = if (illum < DARK_MOON_ILLUMINATION) { _ -> true } else { t -> sky.body(Body.MOON, t).altDeg < 0.0 }
        var best: BestNight? = null
        var start: Instant? = null
        var last: Instant? = null
        var maxAlt = -90.0
        fun close() {
            val s = start
            val e = last
            if (s != null && e != null && e > s) {
                val cand = BestNight(night.eveningDate, s, e, maxAlt)
                if (best == null || cand.duration > best!!.duration) best = cand
            }
            start = null
            last = null
            maxAlt = -90.0
        }
        for ((t, alt) in vis.curve) {
            val ok = t >= dusk && t <= dawn && alt >= minAltDeg && moonFree(t)
            if (ok) {
                if (start == null) start = t
                last = t
                maxAlt = maxOf(maxAlt, alt)
            } else {
                close()
            }
        }
        close()
        return best?.takeIf { it.duration >= MIN_DURATION }
    }
}
