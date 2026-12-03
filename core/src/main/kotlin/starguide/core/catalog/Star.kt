package starguide.core.catalog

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
) {
    val displayNameRu: String get() = nameRu ?: designation ?: "HIP $hip"
    val id: String get() = "HIP:$hip"
}
