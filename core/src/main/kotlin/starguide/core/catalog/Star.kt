package starguide.core.catalog

import starguide.core.i18n.L10n
import starguide.core.i18n.Lang

/** Звезда каталога (J2000). [designation] — обозначение Байера/Флемстида, например «α Lyr». */
data class Star(
    val hip: Int,
    val raDeg: Double,
    val decDeg: Double,
    val mag: Double,
    val bv: Double?,
    val con: String,
    val designation: String?,
    val nameLatin: String?,
    val nameRu: String?,
    val nameUk: String? = null,
) {
    /** Собственное имя на текущем языке (английский — латинское имя IAU), иначе обозначение, иначе «HIP n». */
    val displayName: String
        get() = when (L10n.lang) {
            Lang.EN -> nameLatin
            Lang.RU -> nameRu
            Lang.UK -> nameUk ?: nameRu
        } ?: designation ?: "HIP $hip"

    /** Есть ли у звезды собственное имя (для подписей ярких звёзд). */
    val hasProperName: Boolean get() = nameLatin != null || nameRu != null
    val id: String get() = "HIP:$hip"
}
