package starguide.core.catalog

internal object CatalogLoader {
    private fun lines(name: String): List<List<String>> {
        val stream = requireNotNull(CatalogLoader::class.java.getResourceAsStream("/catalog/$name")) { "нет ресурса /catalog/$name" }
        return stream.bufferedReader(Charsets.UTF_8).useLines { seq ->
            seq.drop(1).filter { it.isNotBlank() }.map { it.split('\t') }.toList()
        }
    }

    private fun List<String>.str(i: Int): String? = getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() }
    private fun List<String>.dbl(i: Int): Double? = str(i)?.toDoubleOrNull()

    fun load(): Catalog {
        val stars = lines("stars.tsv").map { r ->
            Star(
                hip = r[0].toInt(), raDeg = r[1].toDouble(), decDeg = r[2].toDouble(), mag = r[3].toDouble(), bv = r.dbl(4),
                con = r.str(5) ?: "", designation = r.str(6), nameLatin = r.str(7), nameRu = r.str(8), nameUk = r.str(9),
            )
        }
        val polylines = HashMap<String, MutableList<IntArray>>()
        for (r in lines("constellation_lines.tsv")) {
            polylines.getOrPut(r[0]) { mutableListOf() }.add(r[1].split(',').map { it.trim().toInt() }.toIntArray())
        }
        val cons = lines("constellations.tsv").map { r ->
            Constellation(r[0], r[1], r[2], r[3].toDouble(), r[4].toDouble(), polylines[r[0]].orEmpty(), nameUk = r.str(5) ?: "")
        }
        val dsos = lines("dso.tsv").map { r ->
            DeepSkyObject(
                id = r[0], altIds = r.str(1)?.split(';')?.filter { it.isNotBlank() }.orEmpty(), nameRu = r[2],
                type = DsoType.valueOf(r[3]), raDeg = r[4].toDouble(), decDeg = r[5].toDouble(), mag = r.dbl(6),
                sizeMajArcmin = r.dbl(7), sizeMinArcmin = r.dbl(8), con = r.str(9) ?: "", difficulty = r.str(10)?.toIntOrNull() ?: 2,
                messier = r.str(11)?.toIntOrNull(), descriptionRu = r.str(12) ?: "",
                nameEn = r.str(13) ?: "", nameUk = r.str(14) ?: "", descriptionEn = r.str(15) ?: "", descriptionUk = r.str(16) ?: "",
            )
        }
        return Catalog(stars, cons, dsos)
    }
}
