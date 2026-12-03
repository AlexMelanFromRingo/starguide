package starguide.core.plan

import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.searchAltitude
import io.github.cosinekitty.astronomy.searchHourAngle
import io.github.cosinekitty.astronomy.searchRiseSet
import starguide.core.i18n.tr
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.sky.toAeTime
import starguide.core.sky.toInstant
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import io.github.cosinekitty.astronomy.Body as AeBody

/** Какая ночь по освещённости Солнцем. */
enum class NightKind {
    /** Есть астрономическая темнота (Солнце ниже −18°). */
    NORMAL,

    /** Солнце опускается ниже −12°, но не ниже −18°. */
    NO_ASTRO_DARKNESS,

    /** Солнце заходит, но не опускается ниже −12° (белая ночь). */
    NO_NAUTICAL_DARKNESS,

    /** Солнце не заходит. */
    POLAR_DAY,

    /** Солнце не восходит. */
    POLAR_NIGHT;

    /** Короткое пояснение на текущем языке. */
    val description: String
        get() = when (this) {
            NORMAL -> tr("Full astronomical darkness", "Полная астрономическая темнота", "Повна астрономічна темрява")
            NO_ASTRO_DARKNESS -> tr(
                "No astronomical darkness: the sky stays in nautical twilight",
                "Нет астрономической темноты: небо остаётся в навигационных сумерках",
                "Немає астрономічної темряви: небо лишається в навігаційних сутінках",
            )
            NO_NAUTICAL_DARKNESS -> tr(
                "White night: the Sun stays above −12°",
                "Белая ночь: Солнце не опускается ниже −12°",
                "Біла ніч: Сонце не опускається нижче −12°",
            )
            POLAR_DAY -> tr("Polar day: the Sun doesn't set", "Полярный день: Солнце не заходит", "Полярний день: Сонце не заходить")
            POLAR_NIGHT -> tr("Polar night: the Sun doesn't rise", "Полярная ночь: Солнце не восходит", "Полярна ніч: Сонце не сходить")
        }
}

/**
 * Границы ночи, которая начинается вечером [eveningDate] (местная дата в [zone]).
 * Сумерки — по центру Солнца без рефракции (−6°, −12°, −18°), восход/заход — по верхнему краю с рефракцией.
 * [minSunAltDeg]/[maxSunAltDeg] — геометрическая высота Солнца в нижней (около полуночи) и верхней кульминации.
 */
data class NightBounds(
    val eveningDate: LocalDate,
    val zone: ZoneId,
    val sunset: Instant?,
    val civilDusk: Instant?,
    val nauticalDusk: Instant?,
    val astroDusk: Instant?,
    val astroDawn: Instant?,
    val nauticalDawn: Instant?,
    val civilDawn: Instant?,
    val sunrise: Instant?,
    val kind: NightKind,
    val minSunAltDeg: Double? = null,
    val maxSunAltDeg: Double? = null,
) {
    /**
     * Начало «ночи» для перебора: закат; в полярную ночь — первое из вечерних сумерек (гражданские → навигационные →
     * астрономические), чтобы окно вмещало всю темноту; если нет ничего — местные 18:00.
     */
    val windowStart: Instant
        get() = sunset ?: civilDusk ?: nauticalDusk ?: astroDusk ?: eveningDate.atTime(18, 0).atZone(zone).toInstant()

    /** Конец «ночи» для перебора: восход (или последнее из утренних сумерек), иначе местные 06:00; всегда позже [windowStart]. */
    val windowEnd: Instant
        get() {
            val end = sunrise ?: civilDawn ?: nauticalDawn ?: astroDawn ?: eveningDate.plusDays(1).atTime(6, 0).atZone(zone).toInstant()
            return if (end > windowStart) end else windowStart.plus(Duration.ofHours(12))
        }

    /**
     * Тёмный промежуток: астрономическая темнота, иначе навигационная; в полярную ночь без сумерек,
     * когда Солнце весь день ниже −12°, — всё окно [windowStart]…[windowEnd]. Null, если темноты нет.
     */
    val darkStart: Instant? get() = darkInterval()?.first
    val darkEnd: Instant? get() = darkInterval()?.second

    /** Длительность тёмного промежутка. */
    val darkDuration: Duration get() = darkInterval()?.let { Duration.between(it.first, it.second) } ?: Duration.ZERO

    private fun darkInterval(): Pair<Instant, Instant>? {
        fun pair(dusk: Instant?, dawn: Instant?): Pair<Instant, Instant>? {
            if (dusk == null && dawn == null) return null
            val s = dusk ?: windowStart
            val e = dawn ?: windowEnd
            return if (e > s) s to e else null
        }
        return pair(astroDusk, astroDawn)
            ?: pair(nauticalDusk, nauticalDawn)
            ?: if (kind == NightKind.POLAR_NIGHT && (maxSunAltDeg ?: -90.0) < -12.0) windowStart to windowEnd else null
    }
}

object Night {
    private const val HORIZON_DEG = -0.833

    /**
     * Границы ночи. Не бросает исключений ни для какой широты и даты: в полярный день/ночь и белые ночи
     * отсутствующие события — null, а [NightBounds.kind] объясняет почему.
     */
    fun bounds(loc: GeoLocation, eveningDate: LocalDate, zone: ZoneId): NightBounds {
        val observer = Observer(loc.latDeg, loc.lonDeg, loc.heightM)
        val sky = SkyModel(loc)
        val clockNoon = eveningDate.atTime(12, 0).atZone(zone).toInstant()
        // Солнечная полночь — ближайшая нижняя кульминация Солнца после местного полудня.
        val midnight: Instant = safe { searchHourAngle(AeBody.Sun, observer, 12.0, clockNoon.toAeTime(), +1).time.toInstant() }
            ?.takeIf { Duration.between(clockNoon, it) in Duration.ZERO..Duration.ofHours(26) }
            ?: clockNoon.plus(Duration.ofHours(12))
        val noonBefore = midnight.minus(Duration.ofHours(12))
        val tNoon = noonBefore.toAeTime()
        val tMid = midnight.toAeTime()

        fun dusk(alt: Double) = safe { searchAltitude(AeBody.Sun, observer, Direction.Set, tNoon, 0.5, alt) }?.toInstant()
        fun dawn(alt: Double) = safe { searchAltitude(AeBody.Sun, observer, Direction.Rise, tMid, 0.5, alt) }?.toInstant()
        val sunset = safe { searchRiseSet(AeBody.Sun, observer, Direction.Set, tNoon, 0.5) }?.toInstant()
        val sunrise = safe { searchRiseSet(AeBody.Sun, observer, Direction.Rise, tMid, 0.5) }?.toInstant()

        val minAlt = safe { sky.body(Body.SUN, midnight, refraction = false).altDeg } ?: Double.NaN
        val maxAlt = safe { sky.body(Body.SUN, noonBefore, refraction = false).altDeg } ?: Double.NaN

        val upAtMidnight = minAlt > HORIZON_DEG
        val downAtNoon = maxAlt < HORIZON_DEG
        val kind = when {
            sunset == null && sunrise == null && upAtMidnight -> NightKind.POLAR_DAY
            sunset == null && sunrise == null && downAtNoon -> NightKind.POLAR_NIGHT
            upAtMidnight -> NightKind.POLAR_DAY
            minAlt.isNaN() -> NightKind.NORMAL
            minAlt > -12.0 -> NightKind.NO_NAUTICAL_DARKNESS
            minAlt > -18.0 -> NightKind.NO_ASTRO_DARKNESS
            else -> NightKind.NORMAL
        }

        return NightBounds(
            eveningDate = eveningDate, zone = zone,
            sunset = sunset, civilDusk = dusk(-6.0), nauticalDusk = dusk(-12.0), astroDusk = dusk(-18.0),
            astroDawn = dawn(-18.0), nauticalDawn = dawn(-12.0), civilDawn = dawn(-6.0), sunrise = sunrise,
            kind = kind,
            minSunAltDeg = minAlt.takeUnless { it.isNaN() },
            maxSunAltDeg = maxAlt.takeUnless { it.isNaN() },
        )
    }

    /** Дата вечера, к которому относится момент [now]: до местного полудня — вчерашний вечер. */
    /**
     * Вечер «ближайшей ночи» для планирования: до восхода (конца ночного окна) — текущая ночь,
     * после него — наступающий вечер. В отличие от [eveningDateOf], днём это уже сегодняшний вечер.
     */
    fun tonightDate(loc: GeoLocation, now: Instant, zone: ZoneId): LocalDate {
        val d = eveningDateOf(now, zone)
        val end = bounds(loc, d, zone).windowEnd
        return if (!now.isBefore(end)) d.plusDays(1) else d
    }

    fun eveningDateOf(now: Instant, zone: ZoneId): LocalDate {
        val local = now.atZone(zone)
        return if (local.hour < 12) local.toLocalDate().minusDays(1) else local.toLocalDate()
    }

    /** Поиски Astronomy Engine могут бросить InternalError в вырожденных случаях — считаем, что события нет. */
    internal inline fun <T> safe(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        null
    } catch (e: InternalError) {
        null
    }
}
