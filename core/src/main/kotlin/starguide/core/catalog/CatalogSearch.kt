package starguide.core.catalog

import starguide.core.sky.Body

/** Поиск по русским и латинским названиям и обозначениям; регистр, пробелы и «ё/е» не важны. */
internal class CatalogSearch(private val catalog: Catalog) {
    private data class Entry(val hit: CatalogHit, val keys: List<String>, val rank: Double)

    private val entries: List<Entry> = buildList {
        for (d in catalog.dsos) {
            val keys = (listOf(d.id, d.nameRu, d.nameEn, d.nameUk) + d.altIds).filter { it.isNotBlank() }.map(::norm)
            add(Entry(CatalogHit.DsoHit(d), keys, 0.0 + (d.messier?.let { 0.0 } ?: 0.5)))
        }
        for (c in catalog.constellations) {
            add(Entry(CatalogHit.ConstellationHit(c), listOf(c.nameRu, c.latin, c.abbr, c.nameUk).filter { it.isNotBlank() }.map(::norm), 0.2))
        }
        for (b in Body.entries) add(Entry(CatalogHit.BodyHit(b), listOf(b.names.ru, b.names.en, b.names.uk, b.name).map(::norm).distinct(), 0.1))
        for (s in catalog.stars) {
            val keys = listOfNotNull(s.nameRu, s.nameUk, s.nameLatin, s.designation, "HIP${s.hip}").map(::norm)
            if (keys.isNotEmpty()) add(Entry(CatalogHit.StarHit(s), keys, 1.0 + s.mag / 10.0))
        }
    }

    fun search(query: String, limit: Int): List<CatalogHit> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<Double, CatalogHit>>()
        for (e in entries) {
            var best = Double.MAX_VALUE
            for (k in e.keys) {
                val s = when {
                    k == q -> 0.0
                    k.startsWith(q) -> 1.0
                    // «m 31» не должно находить M310…: префикс с цифрой в конце запроса допускаем только при точном номере
                    q.last().isDigit() && k.startsWith(q) -> 1.0
                    k.contains(q) -> 2.0
                    // запрос — основа слова: «андромеды» ↔ «андромеда»
                    q.length >= 5 && k.contains(q.dropLast(1)) -> 2.5
                    else -> continue
                }
                if (q.last().isDigit() && s >= 1.0 && k.length > q.length && k[q.length].isDigit()) continue
                if (s < best) best = s
            }
            if (best < Double.MAX_VALUE) scored += (best * 10 + e.rank) to e.hit
        }
        return scored.sortedBy { it.first }.map { it.second }.distinctBy { it.id }.take(limit)
    }

    companion object {
        fun norm(s: String): String = s.lowercase()
            .replace('ё', 'е')
            .replace('ї', 'і').replace('є', 'е').replace('ґ', 'г')
            .replace(Regex("[\\s\\u2009\\-–—«»\"'.,()]"), "")
    }
}
