package starguide.core.sky

import io.github.cosinekitty.astronomy.Body as AeBody

/** Тела Солнечной системы, которые показывает приложение. */
enum class Body(val nameRu: String, internal val ae: AeBody) {
    SUN("Солнце", AeBody.Sun),
    MOON("Луна", AeBody.Moon),
    MERCURY("Меркурий", AeBody.Mercury),
    VENUS("Венера", AeBody.Venus),
    MARS("Марс", AeBody.Mars),
    JUPITER("Юпитер", AeBody.Jupiter),
    SATURN("Сатурн", AeBody.Saturn),
    URANUS("Уран", AeBody.Uranus),
    NEPTUNE("Нептун", AeBody.Neptune);

    /** Идентификатор для журнала и навигации: "BODY:MARS". */
    val id: String get() = "BODY:$name"

    companion object {
        val PLANETS = listOf(MERCURY, VENUS, MARS, JUPITER, SATURN, URANUS, NEPTUNE)
        fun fromId(id: String): Body? = if (id.startsWith("BODY:")) entries.firstOrNull { it.name == id.removePrefix("BODY:") } else null
    }
}
