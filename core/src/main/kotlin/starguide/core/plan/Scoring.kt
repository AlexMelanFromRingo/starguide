package starguide.core.plan

import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.i18n.tr
import starguide.core.sky.Body
import starguide.core.sky.SkyModel
import starguide.core.weather.Forecast
import starguide.core.weather.WeatherHour
import java.time.Duration
import java.time.Instant
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Оценка часа 0..100: 100 × тьма × облака × (1 − 0,7·Луна) × погодные множители.
 * [cloudFactor] — null, если прогноза нет (оценка только по астрономии). [notes] — пояснения на текущем языке.
 */
data class HourScore(
    val time: Instant,
    val score: Int,
    val darkness: Double,
    val cloudFactor: Double?,
    val moonPenalty: Double,
    val weather: WeatherHour?,
    val dewRisk: Boolean,
    val notes: List<String>,
)

/** Окно подряд идущих часов с оценкой не ниже порога: [start] — начало первого часа, [end] — конец последнего. */
data class ScoreWindow(val start: Instant, val end: Instant, val maxScore: Int, val meanScore: Int, val meanCloud: Int?) {
    val duration: Duration get() = Duration.between(start, end)
}

/** Формулы оценки — дизайн, раздел 5.4. */
object Scoring {
    /** Тьма по высоте центра Солнца (без рефракции): ≤ −18° → 1; −18…−12° → 1…0,6; −12…−6° → 0,6…0,15; выше −6° → 0. */
    fun darkness(sunAltDeg: Double): Double = when {
        sunAltDeg <= -18.0 -> 1.0
        sunAltDeg <= -12.0 -> 0.6 + 0.4 * (-12.0 - sunAltDeg) / 6.0
        sunAltDeg <= -6.0 -> 0.15 + 0.45 * (-6.0 - sunAltDeg) / 6.0
        else -> 0.0
    }

    /** (1 − эфф)^1,5, где эфф = 1 − (1−low)(1−mid)(1−0,5·high). */
    fun cloudFactor(w: WeatherHour): Double {
        val low = w.cloudLow.coerceIn(0, 100) / 100.0
        val mid = w.cloudMid.coerceIn(0, 100) / 100.0
        val high = w.cloudHigh.coerceIn(0, 100) / 100.0
        val clearSky = (1 - low) * (1 - mid) * (1 - 0.5 * high)
        return clearSky.coerceIn(0.0, 1.0).pow(1.5)
    }

    /** Помеха Луны 0..1: если Луна над горизонтом — освещённость × (0,4 + 0,6·sin h), иначе 0. */
    fun moonPenalty(moonAltDeg: Double, illumination: Double): Double =
        if (moonAltDeg < 0.0) 0.0 else illumination.coerceIn(0.0, 1.0) * (0.4 + 0.6 * sin(Math.toRadians(moonAltDeg.coerceAtMost(90.0))))

    fun hour(sky: SkyModel, t: Instant, w: WeatherHour?): HourScore {
        val sunAlt = sky.body(Body.SUN, t, refraction = false).altDeg
        val moonAlt = sky.body(Body.MOON, t).altDeg
        return fromSky(t, sunAlt, moonAlt, sky.moonIllumination(t), w)
    }

    /** Оценки с шагом [stepMin] минут на сетке, кратной шагу (UTC), от [from] до [to] включительно. */
    fun hourly(sky: SkyModel, from: Instant, to: Instant, forecast: Forecast?, stepMin: Long = 60): List<HourScore> =
        grid(from, to, stepMin).map { t -> hour(sky, t, forecast?.at(t)) }

    /** Окна подряд идущих оценок ≥ [threshold]; разрыв во времени больше полутора шагов тоже разделяет окна. */
    fun windows(scores: List<HourScore>, threshold: Int = 45): List<ScoreWindow> {
        if (scores.isEmpty()) return emptyList()
        val step = typicalStep(scores.map { it.time })
        val out = ArrayList<ScoreWindow>()
        var run = ArrayList<HourScore>()
        fun flush() {
            if (run.isEmpty()) return
            val clouds = run.mapNotNull { it.weather?.cloudTotal }
            out += ScoreWindow(
                start = run.first().time,
                end = run.last().time.plus(step),
                maxScore = run.maxOf { it.score },
                meanScore = run.map { it.score }.average().roundToInt(),
                meanCloud = if (clouds.isEmpty()) null else clouds.average().roundToInt(),
            )
            run = ArrayList()
        }
        for (s in scores) {
            val contiguous = run.isEmpty() || Duration.between(run.last().time, s.time) <= step.multipliedBy(3).dividedBy(2)
            if (s.score >= threshold && contiguous) {
                run += s
            } else {
                flush()
                if (s.score >= threshold) run += s
            }
        }
        flush()
        return out
    }

    // ----- внутреннее -----

    internal fun fromSky(t: Instant, sunAlt: Double, moonAlt: Double, illumination: Double, w: WeatherHour?): HourScore {
        val dark = darkness(sunAlt)
        val moon = moonPenalty(moonAlt, illumination)
        val cloud = w?.let(::cloudFactor)
        var mod = 1.0
        val notes = ArrayList<String>()
        when {
            dark <= 0.0 -> notes += tr("Too bright: the Sun is too high", "Светло: Солнце слишком высоко", "Світло: Сонце надто високо")
            dark < 1.0 -> notes += tr("Twilight", "Сумерки", "Сутінки")
        }
        if (moon > 0.05) {
            val p = pct(illumination)
            notes += tr("The Moon is up, $p lit", "Луна над горизонтом, освещена на $p", "Місяць над горизонтом, освітлений на $p")
        }
        var dew = false
        if (w != null) {
            if (w.cloudTotal >= 30) {
                val c = pct(w.cloudTotal / 100.0)
                notes += tr("Clouds $c", "Облачность $c", "Хмарність $c")
            }
            val hum = w.humidity
            if (hum != null && hum > 90) {
                mod *= 0.8
                notes += tr("High humidity (${pct(hum / 100.0)})", "Высокая влажность (${pct(hum / 100.0)})", "Висока вологість (${pct(hum / 100.0)})")
            }
            val temp = w.temperatureC
            val dp = w.dewPointC
            if (temp != null && dp != null && temp - dp < 2.0) {
                dew = true
                notes += tr("Dew risk: the temperature is close to the dew point — warm the lens",
                    "Риск росы: температура близка к точке росы — подогрейте объектив",
                    "Ризик роси: температура близька до точки роси — підігрійте об'єктив")
            }
            val wind = maxOf(w.windKmh ?: 0.0, w.gustKmh ?: 0.0)
            if (wind > 25.0) {
                mod *= if (wind > 40.0) 0.4 else 0.7
                val v = L10n.num(wind, 0)
                notes += tr("Wind up to $v km/h — use a sturdy tripod", "Ветер до $v км/ч — нужен устойчивый штатив", "Вітер до $v км/год — потрібен стійкий штатив")
            }
            val vis = w.visibilityM
            if (vis != null && vis < 5000.0) {
                mod *= 0.6
                val v = L10n.num(vis / 1000.0, 1)
                notes += tr("Haze: visibility $v km", "Дымка: видимость $v км", "Серпанок: видимість $v км")
            }
            val pp = w.precipProb
            if (pp != null && pp > 40) {
                mod *= 0.3
                notes += tr("Precipitation likely (${pct(pp / 100.0)})", "Вероятны осадки (${pct(pp / 100.0)})", "Ймовірні опади (${pct(pp / 100.0)})")
            }
        }
        val score = (100.0 * dark * (cloud ?: 1.0) * (1.0 - 0.7 * moon) * mod).roundToInt().coerceIn(0, 100)
        return HourScore(t, score, dark, cloud, moon, w, dew, notes)
    }

    /** Моменты на сетке, кратной шагу от начала эпохи (не зависит от часового пояса и перехода на летнее время). */
    internal fun grid(from: Instant, to: Instant, stepMin: Long): List<Instant> {
        require(stepMin > 0) { "шаг должен быть положительным" }
        if (from > to) return emptyList()
        val stepS = stepMin * 60
        var s = Math.floorDiv(from.epochSecond + stepS - 1, stepS) * stepS
        if (s < from.epochSecond) s += stepS
        val out = ArrayList<Instant>()
        while (s <= to.epochSecond) {
            out += Instant.ofEpochSecond(s)
            s += stepS
        }
        return out
    }

    internal fun typicalStep(times: List<Instant>): Duration {
        val d = times.zipWithNext { a, b -> Duration.between(a, b) }.filter { !it.isNegative && !it.isZero }.sorted()
        return if (d.isEmpty()) Duration.ofHours(1) else d[(d.size - 1) / 2]
    }

    internal fun pct(fraction: Double): String {
        val v = L10n.num(fraction * 100.0, 0)
        return if (L10n.lang == Lang.EN) "$v%" else "$v %"
    }
}
