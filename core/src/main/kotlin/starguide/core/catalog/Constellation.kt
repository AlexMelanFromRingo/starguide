package starguide.core.catalog

import starguide.core.i18n.LocalizedText

/** Созвездие: подпись в точке ([labelRaDeg], [labelDecDeg]) и линии-«фигуры» как полилинии из номеров HIP. */
data class Constellation(
    val abbr: String,
    val latin: String,
    val nameRu: String,
    val labelRaDeg: Double,
    val labelDecDeg: Double,
    val lines: List<IntArray>,
    val nameUk: String = "",
) {
    /** Название на текущем языке; по-английски — латинское (как принято у астрономов). */
    val name: String get() = LocalizedText(latin, nameRu, nameUk).get()

    /** Идентификатор для журнала и навигации: "CON:Ori". */
    val id: String get() = "CON:$abbr"

    override fun equals(other: Any?) = other is Constellation && other.abbr == abbr
    override fun hashCode() = abbr.hashCode()
}
