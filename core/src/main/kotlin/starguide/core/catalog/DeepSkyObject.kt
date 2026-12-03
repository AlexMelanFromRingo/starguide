package starguide.core.catalog

enum class DsoType(val nameRu: String) {
    GALAXY("галактика"),
    GLOBULAR("шаровое скопление"),
    OPEN_CLUSTER("рассеянное скопление"),
    NEBULA("туманность"),
    PLANETARY("планетарная туманность"),
    SUPERNOVA_REMNANT("остаток сверхновой"),
    DOUBLE_STAR("двойная звезда"),
    ASTERISM("астеризм"),
    MILKY_WAY("Млечный Путь"),
    STAR_CLOUD("звёздное облако"),
}

/** Объект дальнего космоса (J2000). Размеры — угловые минуты, [difficulty]: 1 легко, 2 средне, 3 трудно для телефона. */
data class DeepSkyObject(
    val id: String,
    val altIds: List<String>,
    val nameRu: String,
    val type: DsoType,
    val raDeg: Double,
    val decDeg: Double,
    val mag: Double?,
    val sizeMajArcmin: Double?,
    val sizeMinArcmin: Double?,
    val con: String,
    val descriptionRu: String,
    val difficulty: Int,
    val messier: Int?,
) {
    /** Обозначение для подписи: «M31», «NGC 7000». */
    val designation: String get() = id.replace(Regex("^(NGC|IC|Mel|Cr|Sh2-|B)(\\d)"), "$1 $2")
}
