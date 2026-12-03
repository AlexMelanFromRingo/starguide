package starguide.core.catalog

/** Созвездие: подпись в точке ([labelRaDeg], [labelDecDeg]) и линии-«фигуры» как полилинии из номеров HIP. */
data class Constellation(
    val abbr: String,
    val latin: String,
    val nameRu: String,
    val labelRaDeg: Double,
    val labelDecDeg: Double,
    val lines: List<IntArray>,
) {
    /** Идентификатор для журнала и навигации: "CON:Ori". */
    val id: String get() = "CON:$abbr"

    override fun equals(other: Any?) = other is Constellation && other.abbr == abbr
    override fun hashCode() = abbr.hashCode()
}
