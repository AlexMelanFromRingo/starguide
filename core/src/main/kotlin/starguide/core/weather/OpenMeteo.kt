package starguide.core.weather

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import starguide.core.sky.GeoLocation
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt

/** Open-Meteo: построитель запроса и разбор ответа (без сети). */
object OpenMeteo {
    const val BASE_URL = "https://api.open-meteo.com/v1/forecast"

    val HOURLY_FIELDS = listOf(
        "cloud_cover", "cloud_cover_low", "cloud_cover_mid", "cloud_cover_high",
        "relative_humidity_2m", "dew_point_2m", "temperature_2m",
        "wind_speed_10m", "wind_gusts_10m", "visibility", "precipitation_probability",
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** URL запроса прогноза на 16 дней; координаты округлены до 0,01° (приватность). */
    fun url(loc: GeoLocation): String {
        val lat = String.format(Locale.ROOT, "%.2f", loc.latDeg)
        val lon = String.format(Locale.ROOT, "%.2f", loc.lonDeg)
        return "$BASE_URL?latitude=$lat&longitude=$lon&hourly=${HOURLY_FIELDS.joinToString(",")}" +
            "&forecast_days=16&timezone=auto&timeformat=unixtime"
    }

    /**
     * Разбирает ответ Open-Meteo. Терпит null внутри почасовых массивов и отсутствие необязательных массивов;
     * часы без облачности или с нечитаемым временем (в т. ч. вне диапазона [Instant]) пропускаются.
     * Бросает только [WeatherFormatException], если ответ — не прогноз.
     */
    fun parse(json: String, fetchedAt: Instant): Forecast = try {
        parseUnsafe(json, fetchedAt)
    } catch (e: WeatherFormatException) {
        throw e
    } catch (e: RuntimeException) {
        // мусор, которого разбор не предусмотрел (ответ прокси, битый кэш), — тоже «не прогноз»
        throw WeatherFormatException("ответ погоды не разобран: ${e.message}", e)
    }

    private fun parseUnsafe(json: String, fetchedAt: Instant): Forecast {
        val root = try {
            this.json.parseToJsonElement(json) as? JsonObject
        } catch (e: Exception) {
            throw WeatherFormatException("ответ погоды — не JSON: ${e.message}", e)
        } ?: throw WeatherFormatException("ответ погоды — не объект JSON")

        if ((root["error"] as? JsonPrimitive)?.booleanOrNull == true) {
            throw WeatherFormatException("Open-Meteo: ${(root["reason"] as? JsonPrimitive)?.content ?: "ошибка"}")
        }
        val lat = root.num("latitude") ?: throw WeatherFormatException("нет latitude")
        val lon = root.num("longitude") ?: throw WeatherFormatException("нет longitude")
        val timezone = (root["timezone"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val utcOffset = root.num("utc_offset_seconds")?.toInt() ?: 0
        val hourly = root["hourly"] as? JsonObject ?: throw WeatherFormatException("нет hourly")
        val times = hourly["time"] as? JsonArray ?: throw WeatherFormatException("нет hourly.time")

        fun col(name: String): JsonArray? = hourly[name] as? JsonArray
        val total = col("cloud_cover")
        val low = col("cloud_cover_low")
        val mid = col("cloud_cover_mid")
        val high = col("cloud_cover_high")
        if (total == null && low == null && mid == null && high == null) throw WeatherFormatException("нет облачности")
        val hum = col("relative_humidity_2m")
        val dew = col("dew_point_2m")
        val temp = col("temperature_2m")
        val wind = col("wind_speed_10m")
        val gust = col("wind_gusts_10m")
        val vis = col("visibility")
        val pp = col("precipitation_probability")

        val hours = ArrayList<WeatherHour>(times.size)
        for (i in times.indices) {
            val t = parseTime(times[i], utcOffset) ?: continue
            val l = low.at(i)
            val m = mid.at(i)
            val h = high.at(i)
            val tot = total.at(i) ?: if (l == null && m == null && h == null) null
            else 100.0 * (1 - (1 - (l ?: 0.0) / 100) * (1 - (m ?: 0.0) / 100) * (1 - (h ?: 0.0) / 100))
            if (tot == null) continue
            // Слоёв нет совсем — считаем всю облачность низкой (самый строгий вариант).
            val noLayers = l == null && m == null && h == null
            hours += WeatherHour(
                time = t,
                cloudTotal = pct(tot),
                cloudLow = pct(if (noLayers) tot else l ?: 0.0),
                cloudMid = pct(m ?: 0.0),
                cloudHigh = pct(h ?: 0.0),
                humidity = hum.at(i)?.let(::pct),
                dewPointC = dew.at(i),
                temperatureC = temp.at(i),
                windKmh = wind.at(i)?.coerceAtLeast(0.0),
                gustKmh = gust.at(i)?.coerceAtLeast(0.0),
                visibilityM = vis.at(i)?.coerceAtLeast(0.0),
                precipProb = pp.at(i)?.let(::pct),
            )
        }
        val sorted = hours.sortedBy { it.time }.distinctBy { it.time }
        return Forecast(fetchedAt, lat, lon, timezone, sorted)
    }

    private fun pct(x: Double): Int = x.roundToInt().coerceIn(0, 100)

    private fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

    private fun JsonArray?.at(i: Int): Double? {
        val e = this?.getOrNull(i) ?: return null
        if (e is JsonNull) return null
        return (e as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
    }

    private fun parseTime(e: kotlinx.serialization.json.JsonElement, utcOffsetSeconds: Int): Instant? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return try {
            if (!p.isString) p.longOrNull?.let { Instant.ofEpochSecond(it) }
            else LocalDateTime.parse(p.content).toInstant(ZoneOffset.ofTotalSeconds(utcOffsetSeconds))
        } catch (_: Exception) {
            // вне диапазона Instant (DateTimeException), неверное смещение пояса, нечитаемая строка — час пропускается
            null
        }
    }
}
