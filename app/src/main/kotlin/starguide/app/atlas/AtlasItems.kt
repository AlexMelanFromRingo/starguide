package starguide.app.atlas

import starguide.core.catalog.Catalog
import starguide.core.catalog.CatalogHit
import starguide.core.catalog.Constellation
import starguide.core.catalog.DeepSkyObject
import starguide.core.catalog.DsoType
import starguide.core.catalog.Star
import starguide.core.i18n.L10n
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.optics.CameraLens
import starguide.core.optics.ExposureAdvisor
import starguide.core.plan.Target
import starguide.core.sky.Body
import starguide.core.sky.SkyModel
import java.text.Collator
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import io.github.cosinekitty.astronomy.Body as AeBody
import io.github.cosinekitty.astronomy.Time as AeTime
import io.github.cosinekitty.astronomy.illumination as aeIllumination

/** Вкладки-чипы атласа. */
enum class AtlasCategory { MESSIER, NGC, CONSTELLATIONS, PLANETS, STARS }

/** Вид объекта — для подписи типа и выбора расчётов. */
enum class AtlasKind { DSO, CONSTELLATION, PLANET, MOON, SUN, STAR }

/**
 * Объект атласа — обёртка над результатом каталога. Подписи (название, тип) берутся при показе,
 * чтобы следовать языку интерфейса.
 */
data class AtlasItem(val hit: CatalogHit) {
    val id: String get() = hit.id

    val kind: AtlasKind
        get() = when (hit) {
            is CatalogHit.DsoHit -> AtlasKind.DSO
            is CatalogHit.ConstellationHit -> AtlasKind.CONSTELLATION
            is CatalogHit.StarHit -> AtlasKind.STAR
            is CatalogHit.BodyHit -> when (hit.body) {
                Body.MOON -> AtlasKind.MOON
                Body.SUN -> AtlasKind.SUN
                else -> AtlasKind.PLANET
            }
        }

    val dso: DeepSkyObject? get() = (hit as? CatalogHit.DsoHit)?.dso
    val star: Star? get() = (hit as? CatalogHit.StarHit)?.star
    val constellation: Constellation? get() = (hit as? CatalogHit.ConstellationHit)?.constellation
    val body: Body? get() = (hit as? CatalogHit.BodyHit)?.body

    /** Название на текущем языке. */
    val title: String get() = hit.title.ifBlank { id }

    /** Обозначение для подзаголовка: «M31», «NGC 7000», «α Lyr», «Ori»; null — нечего добавить к названию. */
    val designation: String?
        get() = when (hit) {
            is CatalogHit.DsoHit -> hit.dso.designation.takeUnless { it.isEmpty() || it.equals(title, ignoreCase = true) }
            is CatalogHit.StarHit -> (hit.star.designation ?: "HIP ${hit.star.hip}").takeUnless { it == title }
            is CatalogHit.ConstellationHit -> hit.constellation.abbr
            is CatalogHit.BodyHit -> null
        }

    /** Звёздная величина из каталога (у планет — считается на момент, см. [AtlasSky.planetMag]). */
    val catalogMag: Double?
        get() = when (hit) {
            is CatalogHit.DsoHit -> hit.dso.mag
            is CatalogHit.StarHit -> hit.star.mag
            else -> null
        }

    /** J2000 неподвижного объекта (у созвездия — точка подписи); null у тел Солнечной системы. */
    val raDec: Pair<Double, Double>?
        get() = when (hit) {
            is CatalogHit.DsoHit -> hit.dso.raDeg to hit.dso.decDeg
            is CatalogHit.StarHit -> hit.star.raDeg to hit.star.decDeg
            is CatalogHit.ConstellationHit -> hit.constellation.labelRaDeg to hit.constellation.labelDecDeg
            is CatalogHit.BodyHit -> null
        }

    /** Цель для [starguide.core.plan.VisibilityCalc]: звёзды и созвездия — как неподвижная точка с тем же id. */
    val target: Target
        get() = when (hit) {
            is CatalogHit.DsoHit -> Target.Dso(hit.dso)
            is CatalogHit.BodyHit -> Target.Planet(hit.body)
            else -> raDec!!.let { (ra, dec) -> fixedTarget(id, ra, dec) }
        }
}

/** Неподвижная точка как цель расчёта видимости (используются только id и координаты). */
internal fun fixedTarget(id: String, raDeg: Double, decDeg: Double): Target = Target.Dso(
    DeepSkyObject(
        id = id, altIds = emptyList(), nameRu = "", type = DsoType.ASTERISM, raDeg = raDeg, decDeg = decDeg,
        mag = null, sizeMajArcmin = null, sizeMinArcmin = null, con = "", descriptionRu = "", difficulty = 1, messier = null,
    ),
)

/** Списки и поиск атласа поверх каталога. Потокобезопасно. */
object AtlasCatalog {
    private val NUMBERED = Regex("^(NGC|IC)\\s?(\\d+)$", RegexOption.IGNORE_CASE)

    /** Объекты вкладки: Мессье по номеру, NGC и др. по каталогу и номеру, созвездия по названию, 7 планет, именные звёзды по блеску. */
    fun items(catalog: Catalog, category: AtlasCategory): List<AtlasItem> = when (category) {
        AtlasCategory.MESSIER -> catalog.dsos.filter { it.messier != null }.sortedBy { it.messier }.map { AtlasItem(CatalogHit.DsoHit(it)) }
        AtlasCategory.NGC -> {
            val coll = collator()
            catalog.dsos.filter { it.messier == null }
                .sortedWith(
                    compareBy<DeepSkyObject>(
                        { NUMBERED.find(it.id)?.groupValues?.get(1)?.uppercase()?.let { p -> if (p == "NGC") 0 else 1 } ?: 2 },
                        { NUMBERED.find(it.id)?.groupValues?.get(2)?.toIntOrNull() ?: 0 },
                    ).thenComparator { a, b -> coll.compare(a.name, b.name) },
                )
                .map { AtlasItem(CatalogHit.DsoHit(it)) }
        }
        AtlasCategory.CONSTELLATIONS -> {
            val coll = collator()
            catalog.constellations.sortedWith { a, b -> coll.compare(a.name, b.name) }.map { AtlasItem(CatalogHit.ConstellationHit(it)) }
        }
        AtlasCategory.PLANETS -> Body.PLANETS.map { AtlasItem(CatalogHit.BodyHit(it)) }
        AtlasCategory.STARS -> catalog.stars.filter { it.hasProperName }.sortedBy { it.mag }.map { AtlasItem(CatalogHit.StarHit(it)) }
    }

    /**
     * Поиск по всему каталогу (без Солнца). Результаты каталога пересортированы: совпадение с началом любого слова
     * названия считается как совпадение с началом названия, поэтому «андромед» находит «Галактику Андромеды» (M31)
     * раньше созвездия; при равенстве — популярные объекты (Мессье) раньше остальных.
     */
    fun search(catalog: Catalog, query: String, limit: Int = 60): List<AtlasItem> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val hits = catalog.search(query, 400).filter { it.id != Body.SUN.id }
        return hits.withIndex()
            .sortedWith(compareBy({ level(it.value, q) * 10 + rank(it.value) }, { it.index }))
            .take(limit)
            .map { AtlasItem(it.value) }
    }

    /** Единый id объекта для сравнения с журналом: «NGC224» → «M31», «con:ori» → «CON:Ori»; неизвестный — как есть. */
    fun canonicalId(catalog: Catalog, id: String): String = catalog.hit(id)?.id ?: id

    /** Множество снятых объектов в единых id. */
    fun canonicalIds(catalog: Catalog, ids: Collection<String>): Set<String> = ids.mapTo(HashSet()) { canonicalId(catalog, it) }

    private fun collator(): Collator = Collator.getInstance(Locale.forLanguageTag(L10n.lang.tag)).apply { strength = Collator.PRIMARY }

    private fun names(hit: CatalogHit): List<String> = when (hit) {
        is CatalogHit.DsoHit -> listOf(hit.dso.id, hit.dso.designation, hit.dso.nameRu, hit.dso.nameEn, hit.dso.nameUk) + hit.dso.altIds
        is CatalogHit.ConstellationHit -> listOf(hit.constellation.nameRu, hit.constellation.latin, hit.constellation.abbr, hit.constellation.nameUk)
        is CatalogHit.BodyHit -> listOf(hit.body.names.en, hit.body.names.ru, hit.body.names.uk, hit.body.name)
        is CatalogHit.StarHit -> listOfNotNull(hit.star.nameRu, hit.star.nameUk, hit.star.nameLatin, hit.star.designation, "HIP${hit.star.hip}")
    }.filter { it.isNotBlank() }

    /** 0 — точное совпадение, 1 — начало названия или слова, 2 — подстрока, 3 — по основе слова (как в каталоге). */
    private fun level(hit: CatalogHit, q: String): Int {
        var best = 3
        for (name in names(hit)) {
            val k = norm(name)
            if (k == q) return 0
            if (k.startsWith(q) || name.split(WORD_SPLIT).any { norm(it).startsWith(q) }) best = minOf(best, 1)
            else if (k.contains(q)) best = minOf(best, 2)
        }
        return best
    }

    private fun rank(hit: CatalogHit): Double = when (hit) {
        is CatalogHit.DsoHit -> if (hit.dso.messier != null) 0.0 else 0.5
        is CatalogHit.ConstellationHit -> 0.2
        is CatalogHit.BodyHit -> 0.1
        is CatalogHit.StarHit -> 1.0 + hit.star.mag / 10.0
    }

    private val WORD_SPLIT = Regex("[\\s\\u2009\\-–—«»\"'.,()]+")

    /** Нормализация как в поиске каталога: регистр, пробелы, «ё/е», украинские буквы не важны. */
    internal fun norm(s: String): String = s.lowercase()
        .replace('ё', 'е')
        .replace('ї', 'і').replace('є', 'е').replace('ґ', 'г')
        .replace(Regex("[\\s\\u2009\\-–—«»\"'.,()]"), "")
}

/** Расчёты положения для атласа. */
object AtlasSky {
    private val extents = ConcurrentHashMap<String, Double>()

    /** Высота и азимут объекта в момент [t]; [frame] — заранее посчитанный поворот (для многих объектов сразу). */
    fun altAz(sky: SkyModel, item: AtlasItem, t: Instant, frame: starguide.core.sky.SkyFrame = sky.frame(t)): Pair<Double, Double> {
        val b = item.body
        if (b != null) return sky.body(b, t).let { it.altDeg to it.azDeg }
        val (ra, dec) = item.raDec!!
        return frame.altAz(ra, dec).let { it.altDeg to it.azDeg }
    }

    /** Склонение объекта (у тел — на момент [t], место не важно). */
    fun decDeg(item: AtlasItem, t: Instant, sky: SkyModel?): Double {
        item.raDec?.let { return it.second }
        val model = sky ?: SkyModel(starguide.core.sky.GeoLocation(0.0, 0.0))
        return model.body(item.body!!, t).decDeg
    }

    /** Блеск и освещённая доля диска тела в момент [t]; null — если Astronomy Engine не смог посчитать. */
    fun bodyLight(body: Body, t: Instant): Pair<Double, Double>? {
        val ae = when (body) {
            Body.SUN -> return null
            Body.MOON -> AeBody.Moon
            Body.MERCURY -> AeBody.Mercury
            Body.VENUS -> AeBody.Venus
            Body.MARS -> AeBody.Mars
            Body.JUPITER -> AeBody.Jupiter
            Body.SATURN -> AeBody.Saturn
            Body.URANUS -> AeBody.Uranus
            Body.NEPTUNE -> AeBody.Neptune
        }
        return try {
            val info = aeIllumination(ae, AeTime.fromMillisecondsSince1970(t.toEpochMilli()))
            info.mag to info.phaseFraction.coerceIn(0.0, 1.0)
        } catch (e: Exception) {
            null
        }
    }

    /** Угловой поперечник созвездия по звёздам его фигуры (наибольшее расстояние между ними), градусы. */
    fun constellationExtentDeg(catalog: Catalog, con: Constellation): Double? {
        val v = extents.getOrPut(con.abbr) {
            val stars = con.lines.flatMap { it.asList() }.distinct().mapNotNull(catalog::star)
            if (stars.size < 2) {
                -1.0
            } else {
                val vs = stars.map { Spherical.eqj(it.raDeg, it.decDeg) }
                var max = 0.0
                for (i in vs.indices) for (j in i + 1 until vs.size) max = maxOf(max, Angles.separationDeg(vs[i], vs[j]))
                max
            }
        }
        return v.takeIf { it > 0 }
    }

    /**
     * Объект как «DSO» заданного размера для советчика кадра: у созвездия — по поперечнику фигуры,
     * у DSO — он сам; у точечных (звёзды, планеты) — null.
     */
    fun framingSubject(catalog: Catalog, item: AtlasItem): DeepSkyObject? {
        item.dso?.let { return it }
        val con = item.constellation ?: return null
        val ext = constellationExtentDeg(catalog, con) ?: return null
        return DeepSkyObject(
            id = item.id, altIds = emptyList(), nameRu = con.nameRu, type = DsoType.ASTERISM, raDeg = con.labelRaDeg, decDeg = con.labelDecDeg,
            mag = null, sizeMajArcmin = ext * 60.0, sizeMinArcmin = null, con = con.abbr, descriptionRu = "", difficulty = 1, messier = null,
        )
    }

    /** Влезает ли объект в кадр объектива [lens]: DSO и созвездия — по советчику кадра, точечные — всегда. */
    fun fits(catalog: Catalog, lens: CameraLens, item: AtlasItem): Boolean {
        val subject = framingSubject(catalog, item) ?: return true
        return ExposureAdvisor.framing(lens, subject).fits
    }
}
