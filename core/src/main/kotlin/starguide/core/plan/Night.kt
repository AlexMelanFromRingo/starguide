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
import java.time.ZoneOffset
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
 * Границы ночи, которая начинается вечером [eveningDate] (дата в [zone]; время показывается в [zone]).
 * Сумерки — по центру Солнца без рефракции (−6°, −12°, −18°), восход/заход — по верхнему краю с рефракцией.
 * [minSunAltDeg]/[maxSunAltDeg] — геометрическая высота Солнца в нижней (около полуночи) и верхней кульминации.
 * [solarMidnight] — нижняя кульминация Солнца этой ночью (опора окна, когда сумерек нет).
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
    val solarMidnight: Instant? = null,
) {
    /**
     * Начало «ночи» для перебора: закат; в полярную ночь — первое из вечерних сумерек (гражданские → навигационные →
     * астрономические), чтобы окно вмещало всю темноту. Если событий нет: в полярную ночь — солнечный полдень
     * (окно — все сутки, Солнце не восходит), иначе — за 6 ч до солнечной полуночи (≈ 18:00 местного солнечного времени).
     */
    val windowStart: Instant
        get() = sunset ?: civilDusk ?: nauticalDusk ?: astroDusk ?: fallback(before = true)

    /** Конец «ночи» для перебора: восход (или последнее из утренних сумерек), иначе — как у [windowStart]; всегда позже начала. */
    val windowEnd: Instant
        get() {
            val end = sunrise ?: civilDawn ?: nauticalDawn ?: astroDawn ?: fallback(before = false)
            return if (end > windowStart) end else windowStart.plus(Duration.ofHours(12))
        }

    /** Граница окна без событий Солнца: от солнечной полуночи (±12 ч в полярную ночь, ±6 ч иначе). */
    private fun fallback(before: Boolean): Instant {
        val m = solarMidnight
            ?: return if (before) eveningDate.atTime(18, 0).atZone(zone).toInstant() else eveningDate.plusDays(1).atTime(6, 0).atZone(zone).toInstant()
        val half = Duration.ofHours(if (kind == NightKind.POLAR_NIGHT) 12 else 6)
        return if (before) m.minus(half) else m.plus(half)
    }

    /**
     * Астрономическая темнота (Солнце ниже −18°) в окне ночи: от [astroDusk] до [astroDawn]; если одного из событий
     * нет — до границы окна; в глубокую полярную ночь (Солнце весь день ниже −18°) — всё окно. Null — темноты нет.
     */
    val astroDark: Pair<Instant, Instant>?
        get() {
            if (astroDusk == null && astroDawn == null) {
                return if (kind == NightKind.POLAR_NIGHT && (maxSunAltDeg ?: 0.0) < -18.0) windowStart to windowEnd else null
            }
            val s = astroDusk ?: windowStart
            val e = astroDawn ?: windowEnd
            return if (e > s) s to e else null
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
        val meanNoon = meanSolarNoon(loc, eveningDate, zone)
        // Солнечная полночь — нижняя кульминация Солнца через 12 ч ± уравнение времени (до 17 мин) после среднего полудня.
        val midnight: Instant = safe { searchHourAngle(AeBody.Sun, observer, 12.0, meanNoon.toAeTime(), +1).time.toInstant() }
            ?.takeIf { Duration.between(meanNoon, it) in Duration.ofHours(11)..Duration.ofHours(13) }
            ?: meanNoon.plus(Duration.ofHours(12))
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
            solarMidnight = midnight,
        )
    }

    /**
     * Средний солнечный полдень места перед ночью вечера [eveningDate] (дата в [zone]).
     *
     * Ночь ищется от солнечного времени места (долгота / 15°·ч), а не от полудня по часам [zone]: если пояс далёк от
     * места (планирование поездки, пояс телефона), полдень по часам может прийтись на солнечную полночь места, и
     * тогда уравнение времени и переход часов давали бы одну ночь двум датам и теряли другую. Дата [zone] переводится
     * в дату по среднему солнечному времени места со сдвигом в целых сутках, постоянным для пары «место — пояс»
     * (по стандартному смещению пояса, без летнего времени), поэтому соседние даты — всегда соседние ночи.
     * Для места в своём поясе (расхождение меньше 12 ч) это та же ночь, что и раньше: первая после местного полудня.
     */
    internal fun meanSolarNoon(loc: GeoLocation, eveningDate: LocalDate, zone: ZoneId): Instant {
        val lmtSeconds = Math.round(loc.lonDeg * 240.0) // 1° долготы — 4 минуты
        val std = runCatching { zone.rules.getStandardOffset(eveningDate.atTime(12, 0).atZone(zone).toInstant()).totalSeconds }
            .getOrDefault(lmtSeconds.toInt())
        val shiftDays = Math.round((std - lmtSeconds) / 86_400.0)
        return eveningDate.minusDays(shiftDays).atTime(12, 0).toInstant(ZoneOffset.UTC).minusSeconds(lmtSeconds)
    }

    /**
     * Вечер «ближайшей ночи» для планирования: до восхода (конца ночного окна) — текущая ночь,
     * после него — наступающий вечер. В отличие от [eveningDateOf], днём это уже сегодняшний вечер.
     */
    fun tonightDate(loc: GeoLocation, now: Instant, zone: ZoneId): LocalDate {
        val d = eveningDateOf(now, zone)
        val end = bounds(loc, d, zone).windowEnd
        return if (!now.isBefore(end)) d.plusDays(1) else d
    }

    /** Дата вечера, к которому относится момент [now]: до местного полудня — вчерашний вечер. */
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
