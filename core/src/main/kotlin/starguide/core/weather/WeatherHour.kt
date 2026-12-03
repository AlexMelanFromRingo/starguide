package starguide.core.weather

import starguide.core.sky.GeoLocation
import java.time.Duration
import java.time.Instant

/** Час прогноза. Облачность — проценты 0..100; необязательные поля — null, если источник их не дал. */
data class WeatherHour(
    val time: Instant,
    val cloudTotal: Int,
    val cloudLow: Int,
    val cloudMid: Int,
    val cloudHigh: Int,
    val humidity: Int?,
    val dewPointC: Double?,
    val temperatureC: Double?,
    val windKmh: Double?,
    val gustKmh: Double?,
    val visibilityM: Double?,
    val precipProb: Int?,
)

/** Почасовой прогноз для места; [hours] отсортированы по времени, без повторов. */
data class Forecast(
    val fetchedAt: Instant,
    val latDeg: Double,
    val lonDeg: Double,
    val timezone: String?,
    val hours: List<WeatherHour>,
) {
    /** Последний час прогноза (или момент загрузки, если часов нет). */
    val horizon: Instant get() = hours.lastOrNull()?.time ?: fetchedAt

    /** Ближайший час прогноза не дальше ±40 минут от [t], иначе null. */
    fun at(t: Instant): WeatherHour? {
        if (hours.isEmpty()) return null
        var lo = 0
        var hi = hours.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (hours[mid].time < t) lo = mid + 1 else hi = mid
        }
        val best = listOfNotNull(hours.getOrNull(lo - 1), hours.getOrNull(lo))
            .minBy { Duration.between(it.time, t).abs() }
        return best.takeIf { Duration.between(it.time, t).abs() <= MAX_GAP }
    }

    private companion object {
        val MAX_GAP: Duration = Duration.ofMinutes(40)
    }
}

/** Ошибка формата ответа погодного сервиса. */
class WeatherFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Источник прогноза (сетевая реализация — в приложении). Вызывать не в главном потоке. */
fun interface WeatherSource {
    fun forecast(location: GeoLocation): Forecast
}
