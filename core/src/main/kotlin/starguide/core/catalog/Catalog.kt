package starguide.core.catalog

import starguide.core.sky.Body

/** Результат поиска по каталогу. */
sealed interface CatalogHit {
    val id: String

    /** Название на текущем языке. */
    val title: String

    data class StarHit(val star: Star) : CatalogHit {
        override val id get() = star.id
        override val title get() = star.displayName
    }

    data class DsoHit(val dso: DeepSkyObject) : CatalogHit {
        override val id get() = dso.id
        override val title get() = dso.name
    }

    data class ConstellationHit(val constellation: Constellation) : CatalogHit {
        override val id get() = constellation.id
        override val title get() = constellation.name
    }

    data class BodyHit(val body: Body) : CatalogHit {
        override val id get() = body.id
        override val title get() = body.displayName
    }
}

/** Неизменяемый каталог неба: звёзды до 6m, 88 созвездий, Мессье и яркие NGC/IC. Потокобезопасен. */
class Catalog(val stars: List<Star>, val constellations: List<Constellation>, val dsos: List<DeepSkyObject>) {
    private val starByHip = stars.associateBy { it.hip }
    private val dsoById = HashMap<String, DeepSkyObject>().apply {
        for (d in dsos) {
            put(normalizeId(d.id), d)
            for (a in d.altIds) putIfAbsent(normalizeId(a), d)
        }
    }
    private val conByAbbr = constellations.associateBy { it.abbr.lowercase() }
    private val searcher by lazy { CatalogSearch(this) }

    fun star(hip: Int): Star? = starByHip[hip]

    /** Поиск DSO по id или альтернативному обозначению («M31», «m 31», «NGC224», «NGC 224»). */
    fun dso(id: String): DeepSkyObject? = dsoById[normalizeId(id)]

    fun constellation(abbr: String): Constellation? = conByAbbr[abbr.removePrefix("CON:").lowercase()]

    fun starsBrighterThan(mag: Double): List<Star> = stars.filter { it.mag <= mag }

    fun search(query: String, limit: Int = 30): List<CatalogHit> = searcher.search(query, limit)

    /** Объект по идентификатору журнала/навигации: "M31", "CON:Ori", "BODY:MARS", "HIP:91262". */
    fun hit(id: String): CatalogHit? = when {
        id.startsWith("CON:") -> constellation(id)?.let { CatalogHit.ConstellationHit(it) }
        id.startsWith("BODY:") -> Body.fromId(id)?.let { CatalogHit.BodyHit(it) }
        id.startsWith("HIP:") -> id.removePrefix("HIP:").toIntOrNull()?.let(::star)?.let { CatalogHit.StarHit(it) }
        else -> dso(id)?.let { CatalogHit.DsoHit(it) }
    }

    companion object {
        internal fun normalizeId(id: String) = id.replace(" ", "").replace(" ", "").uppercase()

        /** Каталог из ресурсов в папке catalog (TSV). Загружается один раз (ленивый синглтон). */
        val default: Catalog by lazy { load() }

        fun load(): Catalog = CatalogLoader.load()
    }
}
