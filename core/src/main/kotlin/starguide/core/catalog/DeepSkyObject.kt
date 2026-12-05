package starguide.core.catalog

import starguide.core.i18n.LocalizedText
import starguide.core.i18n.tr

enum class DsoType(val nameRu: String, private val nameEn: String, private val nameUk: String) {
    GALAXY("галактика", "galaxy", "галактика"),
    GLOBULAR("шаровое скопление", "globular cluster", "кулясте скупчення"),
    OPEN_CLUSTER("рассеянное скопление", "open cluster", "розсіяне скупчення"),
    NEBULA("туманность", "nebula", "туманність"),
    PLANETARY("планетарная туманность", "planetary nebula", "планетарна туманність"),
    SUPERNOVA_REMNANT("остаток сверхновой", "supernova remnant", "залишок наднової"),
    DOUBLE_STAR("двойная звезда", "double star", "подвійна зоря"),
    ASTERISM("астеризм", "asterism", "астеризм"),
    MILKY_WAY("Млечный Путь", "Milky Way", "Чумацький Шлях"),
    STAR_CLOUD("звёздное облако", "star cloud", "зоряна хмара"),
    ;

    /** Название типа на текущем языке. */
    val displayName: String get() = tr(nameEn, nameRu, nameUk)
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
    val nameEn: String = "",
    val nameUk: String = "",
    val descriptionEn: String = "",
    val descriptionUk: String = "",
) {
    /** Название на текущем языке. */
    val name: String get() = LocalizedText(nameEn, nameRu, nameUk).get()

    /** Описание на текущем языке. */
    val description: String get() = LocalizedText(descriptionEn, descriptionRu, descriptionUk).get()

    /**
     * Есть ли у объекта каталожное обозначение (Мессье, NGC, IC, Колдуэлл, Мелотт, Коллиндер, Шарплесс, Барнард).
     * Внутренние id объектов вне каталогов («HYADES», «BARNARD_LOOP», «MWCYG», «GC», «RHOOPH») — не обозначения.
     */
    val isCatalogued: Boolean get() = CATALOGUE_ID.matches(id)

    /** Обозначение для подписи: «M31», «NGC 7000»; пустая строка — у объекта нет каталожного номера (см. [isCatalogued]). */
    val designation: String get() = if (isCatalogued) id.replace(Regex("^(NGC|IC|Mel|Cr|Sh2-|B)(\\d)"), "$1 $2") else ""

    private companion object {
        val CATALOGUE_ID = Regex("^(M|NGC|IC|C|Mel|Cr|Sh2-|B)\\d+[A-Za-z]?$")
    }
}
