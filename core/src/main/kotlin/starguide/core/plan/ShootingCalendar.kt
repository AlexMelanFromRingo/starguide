package starguide.core.plan

import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.weather.Forecast
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Ночь календаря. [moonlessDarkHours] — тёмные часы без Луны (взвешены по тьме: в белые ночи сумерки дают частичный вклад);
 * [hourly] — оценки по целым часам от заката до восхода; [hasForecast] — прогноз покрывает всю ночь;
 * [score] — с прогнозом: maxScore лучшего окна × √min(1, длительность / 3 ч), без прогноза: 100 × min(1, безлунные часы / 6).
 * [events] — события, которые относятся к этой ночи (по [Night.eveningDateOf]).
 * Тексты внутри (причины, события, фаза Луны) — на языке, который был текущим при построении.
 */
data class CalendarNight(
    val night: NightBounds,
    val moon: MoonInfo,
    val moonlessDarkHours: Double,
    val hourly: List<HourScore>,
    val bestWindow: ScoreWindow?,
    val score: Int,
    val hasForecast: Boolean,
    val topTargets: List<RankedTarget>,
    val events: List<SkyEvent>,
)

object ShootingCalendar {
    /** Шаг сетки для ранжирования целей и подсчёта тёмных часов (минуты). */
    private const val STEP_MIN = 15L

    /**
     * Календарь на [days] ночей начиная с вечера [start]. Время перебирается по [Instant] с постоянным шагом,
     * поэтому переход на летнее/зимнее время не задваивает и не теряет часы. Не бросает исключений для любых широт.
     */
    fun build(
        loc: GeoLocation,
        zone: ZoneId,
        start: LocalDate,
        days: Int,
        forecast: Forecast?,
        targets: List<Target>,
        lenses: List<CameraLens>,
        sky: SkyBrightness,
        shotIds: Set<String>,
        topN: Int = 3,
    ): List<CalendarNight> {
        if (days <= 0) return emptyList()
        val model = SkyModel(loc)
        val rangeFrom = start.atTime(12, 0).atZone(zone).toInstant()
        val rangeTo = start.plusDays(days.toLong()).atTime(12, 0).atZone(zone).toInstant().minusMillis(1)
        val events = (Night.safe { EventFinder.find(loc, rangeFrom, rangeTo) } ?: emptyList())
            .groupBy { Night.eveningDateOf(it.time, zone) }
        val uniqueTargets = targets.distinctBy { it.id }

        return (0 until days).map { d ->
            val nb = Night.bounds(loc, start.plusDays(d.toLong()), zone)
            val ns = NightSky(model, nb, STEP_MIN)
            val hasForecast = covers(forecast, nb)
            val hourly = Scoring.hourly(model, nb.windowStart, nb.windowEnd, if (hasForecast) forecast else null)
            val moonless = moonlessDarkHours(ns)
            val best = Scoring.windows(hourly).maxByOrNull(::windowValue)
            val score = if (hasForecast) best?.let { windowValue(it).roundToInt() } ?: 0
            else (100.0 * min(1.0, moonless / 6.0)).roundToInt()
            val top = Night.safe { TargetRanker.rankOn(ns, uniqueTargets, hourly, lenses, sky, shotIds, topN) } ?: emptyList()
            CalendarNight(
                night = nb,
                moon = moonFor(loc, nb),
                moonlessDarkHours = moonless,
                hourly = hourly,
                bestWindow = best,
                score = score.coerceIn(0, 100),
                hasForecast = hasForecast,
                topTargets = top,
                events = events[nb.eveningDate].orEmpty(),
            )
        }
    }

    /** Восход/заход Луны — в ближайшие 36 ч от заката; фаза и освещённость — на середину ночи. */
    private fun moonFor(loc: GeoLocation, nb: NightBounds): MoonInfo {
        val info = Moon.info(loc, nb.windowStart)
        val (illum, phase) = Moon.phaseAt(VisibilityCalc.mid(nb.darkStart ?: nb.windowStart, nb.darkEnd ?: nb.windowEnd))
        return info.copy(illumination = illum, phaseDeg = phase, phaseName = Moon.phaseName(phase))
    }

    /** Ценность окна: лучшая оценка × √min(1, длительность / 3 ч). */
    private fun windowValue(w: ScoreWindow): Double = w.maxScore * sqrt(min(1.0, w.duration.toMinutes() / 180.0))

    /** Прогноз покрывает всю ночь от заката до восхода (с допуском 40 минут, как у [Forecast.at]). */
    private fun covers(forecast: Forecast?, nb: NightBounds): Boolean {
        if (forecast == null || forecast.hours.isEmpty()) return false
        val tol = Duration.ofMinutes(40)
        return nb.windowStart >= forecast.hours.first().time.minus(tol) && nb.windowEnd <= forecast.horizon.plus(tol)
    }

    /** Часы тёмного времени без Луны (помеха Луны ≤ 0,05), взвешенные по тьме; трапеции по сетке. */
    private fun moonlessDarkHours(ns: NightSky): Double {
        val idx = ns.obsIndices
        if (idx.size < 2) return 0.0
        fun f(i: Int): Double {
            val moonFree = Scoring.moonPenalty(ns.moon[i].altDeg, ns.illumination) <= 0.05
            return if (moonFree) Scoring.darkness(ns.sunAlt[i]) else 0.0
        }
        var seconds = 0.0
        for (k in 0 until idx.size - 1) {
            val i = idx[k]
            val j = idx[k + 1]
            seconds += Duration.between(ns.times[i], ns.times[j]).seconds * (f(i) + f(j)) / 2.0
        }
        return seconds / 3600.0
    }

    internal fun interval(n: CalendarNight): Pair<Instant, Instant> =
        n.bestWindow?.let { it.start to it.end }
            ?: n.night.darkStart?.let { it to n.night.darkEnd!! }
            ?: (n.night.windowStart to n.night.windowEnd)
}
