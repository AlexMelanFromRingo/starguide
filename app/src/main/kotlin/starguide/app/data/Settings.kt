package starguide.app.data

import starguide.core.sky.GeoLocation
import java.time.ZoneId

enum class PlaceSource { GPS, MANUAL, DEFAULT }

/** Место наблюдения. [zoneId] — часовой пояс места (IANA), если известен (из ответа Open-Meteo). */
data class Place(val location: GeoLocation, val name: String, val source: PlaceSource, val zoneId: String? = null) {
    fun zone(): ZoneId = zoneId?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
}

/**
 * Настройки приложения. [skyBortle] — засветка по шкале Бортля (2 — тёмное небо … 8 — город).
 * [compassCorrection] — 9 чисел матрицы поправки компаса после калибровки (пусто — нет поправки).
 */
data class Settings(
    val loaded: Boolean = false,
    val place: Place? = null,
    val redMode: Boolean = false,
    val skyBortle: Int = 6,
    val notifyEnabled: Boolean = true,
    val notifyMinScore: Int = 60,
    val voiceGuide: Boolean = false,
    val haptics: Boolean = true,
    val compassCorrection: List<Double> = emptyList(),
    val fovScale: Double = 1.0,
    val captureLensId: String? = null,
    val onboardingDone: Boolean = false,
    val lastNotifiedWindow: Long = 0L,
)
