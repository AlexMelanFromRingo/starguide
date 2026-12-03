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
        // «М31», «НГК 224», «ІС 434» кириллицей — тот же объект, что и латиницей
        val queries = listOfNotNull(q, designation(q)).distinct()
        val scored = ArrayList<Pair<Double, CatalogHit>>()
        for (e in entries) {
            var best = Double.MAX_VALUE
            for (k in e.keys) for (qq in queries) {
                val s = score(k, qq) ?: continue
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

        /**
         * Оценка совпадения ключа [k] с запросом [q] (меньше — лучше); null — не совпадает. Номер не разрывается:
         * «m3» не находит «m31», «224» — «ngc2240» и «ngc1224», но «224» находит «ngc224», «7000» — «ngc7000».
         */
        internal fun score(k: String, q: String): Double? {
            if (k == q) return 0.0
            val at = numberSafeIndexOf(k, q)
            if (at == 0) return 1.0
            if (at > 0) return 2.0
            // запрос — основа слова: «андромеды» ↔ «андромеда» (только для слов, не для номеров)
            if (q.length >= 5 && !q.last().isDigit() && k.contains(q.dropLast(1))) return 2.5
            return null
        }

        /** Первое вхождение [q] в [k], у которого число на границах не продолжается цифрами; −1 — нет такого. */
        private fun numberSafeIndexOf(k: String, q: String): Int {
            var from = 0
            while (true) {
                val i = k.indexOf(q, from)
                if (i < 0) return -1
                val cutsBefore = i > 0 && q.first().isDigit() && k[i - 1].isDigit()
                val end = i + q.length
                val cutsAfter = end < k.length && q.last().isDigit() && k[end].isDigit()
                if (!cutsBefore && !cutsAfter) return i
                from = i + 1
            }
        }

        /** Обозначение каталога: буквы (1–4) и номер — «м31», «нгк224», «hip91262». */
        private val DESIGNATION = Regex("^(\\p{L}{1,4})(\\d+)$")

        /** Кириллические обозначения каталогов (после [norm]). */
        private val CYRILLIC_PREFIX = mapOf(
            "м" to "m",
            "н" to "ngc", "нгк" to "ngc", "нгц" to "ngc", "нгс" to "ngc",
            "ік" to "ic", "ик" to "ic", "іс" to "ic", "ис" to "ic",
            "мел" to "mel", "кр" to "cr", "хип" to "hip", "гип" to "hip",
        )

        /** Кириллические буквы, похожие на латинские (раскладка, набор «на глаз»): «НІР» → «hip», «ІС» → «ic». */
        private val LOOK_ALIKE = mapOf(
            'а' to 'a', 'в' to 'b', 'с' to 'c', 'е' to 'e', 'н' to 'h', 'і' to 'i', 'ј' to 'j', 'к' to 'k',
            'м' to 'm', 'о' to 'o', 'р' to 'p', 'ѕ' to 's', 'т' to 't', 'х' to 'x', 'у' to 'y',
        )

        /**
         * Латинский вариант запроса-обозначения с кириллицей в префиксе («м31» → «m31», «нгк224» → «ngc224»,
         * «ніp91262» → «hip91262»); null — запрос не обозначение или в нём нет кириллицы. Слова («андромеды»)
         * не трогаются: вариант строится только для «буквы + номер».
         */
        internal fun designation(q: String): String? {
            val m = DESIGNATION.matchEntire(q) ?: return null
            val prefix = m.groupValues[1]
            if (prefix.none { it in '\u0400'..'\u04FF' }) return null
            val latin = CYRILLIC_PREFIX[prefix]
                ?: prefix.map { c -> LOOK_ALIKE[c] ?: if (c in 'a'..'z') c else return null }.joinToString("")
            return latin + m.groupValues[2]
        }
    }
}
