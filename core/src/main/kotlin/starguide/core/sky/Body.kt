package starguide.core.sky

import io.github.cosinekitty.astronomy.Body as AeBody
import starguide.core.i18n.LocalizedText

/** Тела Солнечной системы, которые показывает приложение. */
enum class Body(val nameRu: String, private val nameEn: String, private val nameUk: String, internal val ae: AeBody) {
    SUN("Солнце", "Sun", "Сонце", AeBody.Sun),
    MOON("Луна", "Moon", "Місяць", AeBody.Moon),
    MERCURY("Меркурий", "Mercury", "Меркурій", AeBody.Mercury),
    VENUS("Венера", "Venus", "Венера", AeBody.Venus),
    MARS("Марс", "Mars", "Марс", AeBody.Mars),
    JUPITER("Юпитер", "Jupiter", "Юпітер", AeBody.Jupiter),
    SATURN("Сатурн", "Saturn", "Сатурн", AeBody.Saturn),
    URANUS("Уран", "Uranus", "Уран", AeBody.Uranus),
    NEPTUNE("Нептун", "Neptune", "Нептун", AeBody.Neptune);

    /** Название на текущем языке ([starguide.core.i18n.L10n.lang]). */
    val displayName: String get() = names.get()
    val names: LocalizedText get() = LocalizedText(nameEn, nameRu, nameUk)

    /** Идентификатор для журнала и навигации: "BODY:MARS". */
    val id: String get() = "BODY:$name"

    companion object {
        val PLANETS = listOf(MERCURY, VENUS, MARS, JUPITER, SATURN, URANUS, NEPTUNE)
        fun fromId(id: String): Body? = if (id.startsWith("BODY:")) entries.firstOrNull { it.name == id.removePrefix("BODY:") } else null
    }
}
