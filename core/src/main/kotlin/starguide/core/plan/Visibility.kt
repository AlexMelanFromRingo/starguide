package starguide.core.plan

import starguide.core.i18n.tr
import starguide.core.math.AltAz
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.sky.Body
import starguide.core.sky.SkyModel
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Видимость цели за ночь.
 * [windowStart]…[windowEnd] — самый длинный промежуток в тёмное время (астрономическая или навигационная темнота,
 * в белые ночи — гражданские сумерки), когда цель выше порога; [best] — лучший момент (по умолчанию — наибольшая
 * высота в окне; у [TargetRanker] — наибольшая оценка), [transit] — верхняя кульминация внутри ночи,
 * [rise]/[set] — восход и заход внутри ночи (null — не происходят в окне [NightBounds.windowStart]…[NightBounds.windowEnd]),
 * [moonSeparationDeg] — расстояние до Луны в лучший момент, [curve] — высота (с рефракцией) по времени за всю ночь.
 */
data class Visibility(
    val targetId: String,
    val windowStart: Instant?,
    val windowEnd: Instant?,
    val best: Instant?,
    val bestAltDeg: Double,
    val bestAzDeg: Double,
    val transit: Instant?,
    val rise: Instant?,
    val set: Instant?,
    val moonSeparationDeg: Double?,
    val curve: List<Pair<Instant, Double>>,
)

object VisibilityCalc {
    fun compute(sky: SkyModel, target: Target, night: NightBounds, minAltDeg: Double = 25.0, stepMin: Long = 10): Visibility {
        val obs = observingInterval(night)
        val times = sampleTimes(night, obs, stepMin)
        val pos: (Instant) -> AltAz = when (target) {
            is Target.Dso -> { t -> sky.frame(t).altAz(target.dso.raDeg, target.dso.decDeg) }
            is Target.Planet -> { t -> sky.altAz(target.body, t) }
        }
        val aa = times.map(pos)
        val moonSep: (Instant) -> Double? = { t ->
            if (target is Target.Planet && target.body == Body.MOON) null
            else {
                val m = sky.body(Body.MOON, t)
                val p = pos(t)
                Angles.separationDeg(Spherical.enu(m.altDeg, m.azDeg), Spherical.enu(p.altDeg, p.azDeg))
            }
        }
        return build(target.id, times, DoubleArray(aa.size) { aa[it].altDeg }, DoubleArray(aa.size) { aa[it].azDeg },
            obs, minAltDeg, null, pos, moonSep)
    }

    // ----- общее для VisibilityCalc и TargetRanker -----

    /** Тёмный промежуток для съёмки: темнота по [NightBounds.darkStart]; в белые ночи — гражданские сумерки. */
    internal fun observingInterval(night: NightBounds): Pair<Instant, Instant>? {
        val raw = if (night.darkStart != null) night.darkStart!! to night.darkEnd!!
        else if (night.civilDusk != null || night.civilDawn != null) (night.civilDusk ?: night.windowStart) to (night.civilDawn ?: night.windowEnd)
        else return null
        val s = maxOf(raw.first, night.windowStart)
        val e = minOf(raw.second, night.windowEnd)
        return if (e > s) s to e else null
    }

    /** Сетка с шагом [stepMin] плюс точные границы ночи и тёмного промежутка; строго по возрастанию. */
    internal fun sampleTimes(night: NightBounds, obs: Pair<Instant, Instant>?, stepMin: Long): List<Instant> {
        val set = java.util.TreeSet<Instant>()
        set += Scoring.grid(night.windowStart, night.windowEnd, stepMin)
        set += night.windowStart
        set += night.windowEnd
        if (obs != null) {
            set += obs.first
            set += obs.second
        }
        return set.toList()
    }

    internal fun build(
        targetId: String,
        times: List<Instant>,
        alt: DoubleArray,
        az: DoubleArray,
        obs: Pair<Instant, Instant>?,
        minAltDeg: Double,
        bestIndex: Int?,
        pos: (Instant) -> AltAz,
        moonSep: (Instant) -> Double?,
    ): Visibility {
        val n = times.size
        fun inObs(i: Int) = obs != null && times[i] >= obs.first && times[i] <= obs.second

        // Самый длинный промежуток выше порога в тёмное время.
        var run: IntRange? = null
        var runLen = Duration.ofSeconds(-1)
        var i = 0
        while (i < n) {
            if (inObs(i) && alt[i] >= minAltDeg) {
                var j = i
                while (j + 1 < n && inObs(j + 1) && alt[j + 1] >= minAltDeg) j++
                val len = Duration.between(times[i], times[j])
                if (len > runLen) {
                    run = i..j
                    runLen = len
                }
                i = j + 1
            } else {
                i++
            }
        }
        var wStart: Instant? = null
        var wEnd: Instant? = null
        if (run != null) {
            val a = run.first
            val b = run.last
            wStart = if (a > 0 && inObs(a - 1)) crossing(times[a - 1], times[a], minAltDeg, pos) else times[a]
            wEnd = if (b < n - 1 && inObs(b + 1)) crossing(times[b], times[b + 1], minAltDeg, pos) else times[b]
            if (wEnd <= wStart) {
                wStart = null
                wEnd = null
                run = null
            }
        }

        // Верхняя кульминация — максимум кривой внутри ночи, уточнённый золотым сечением.
        var transit: Instant? = null
        if (n >= 3) {
            val k = (0 until n).maxBy { alt[it] }
            if (k in 1 until n - 1) transit = maximize(times[k - 1], times[k + 1], pos)
        }

        var best: Instant? = null
        var bestAa: AltAz
        if (bestIndex != null && bestIndex in 0 until n) {
            best = times[bestIndex]
            bestAa = AltAz(alt[bestIndex], az[bestIndex])
        } else if (run != null) {
            val k = run.maxBy { alt[it] }
            val tr = transit
            if (tr != null && tr >= wStart!! && tr <= wEnd!!) {
                best = tr
                bestAa = pos(tr)
            } else {
                best = times[k]
                bestAa = AltAz(alt[k], az[k])
            }
        } else {
            val idx = (0 until n).filter { inObs(it) }.ifEmpty { (0 until n).toList() }
            val k = idx.maxByOrNull { alt[it] }
            bestAa = if (k != null) AltAz(alt[k], az[k]) else AltAz(Double.NaN, Double.NaN)
        }

        var rise: Instant? = null
        var set: Instant? = null
        for (j in 1 until n) {
            if (rise == null && alt[j - 1] < 0.0 && alt[j] >= 0.0) rise = crossing(times[j - 1], times[j], 0.0, pos)
            if (set == null && alt[j - 1] >= 0.0 && alt[j] < 0.0) set = crossing(times[j - 1], times[j], 0.0, pos)
        }

        val sepAt = best ?: obs?.let { mid(it.first, it.second) } ?: if (n > 0) mid(times.first(), times.last()) else null
        return Visibility(
            targetId = targetId, windowStart = wStart, windowEnd = wEnd, best = best,
            bestAltDeg = bestAa.altDeg, bestAzDeg = bestAa.azDeg, transit = transit, rise = rise, set = set,
            moonSeparationDeg = sepAt?.let(moonSep),
            curve = List(n) { times[it] to alt[it] },
        )
    }

    /** Момент пересечения высоты [level] между [a] и [b] (бисекция, точность ~1 с). */
    private fun crossing(a: Instant, b: Instant, level: Double, pos: (Instant) -> AltAz): Instant {
        var lo = a
        var hi = b
        val rising = pos(a).altDeg < level
        repeat(12) {
            val m = mid(lo, hi)
            val above = pos(m).altDeg >= level
            if (above == rising) hi = m else lo = m
        }
        return mid(lo, hi)
    }

    private fun maximize(a: Instant, b: Instant, pos: (Instant) -> AltAz): Instant {
        val g = 0.6180339887498949
        var lo = a.toEpochMilli().toDouble()
        var hi = b.toEpochMilli().toDouble()
        fun f(x: Double) = pos(Instant.ofEpochMilli(x.toLong())).altDeg
        var x1 = hi - g * (hi - lo)
        var x2 = lo + g * (hi - lo)
        var f1 = f(x1)
        var f2 = f(x2)
        repeat(20) {
            if (f1 < f2) {
                lo = x1; x1 = x2; f1 = f2; x2 = lo + g * (hi - lo); f2 = f(x2)
            } else {
                hi = x2; x2 = x1; f2 = f1; x1 = hi - g * (hi - lo); f1 = f(x1)
            }
        }
        return Instant.ofEpochMilli(((lo + hi) / 2).toLong())
    }

    internal fun mid(a: Instant, b: Instant): Instant = a.plus(Duration.between(a, b).dividedBy(2))
}

/** Стороны света на текущем языке (16 румбов). */
internal object Compass {
    private val EN = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
    private val RU = listOf("С", "ССВ", "СВ", "ВСВ", "В", "ВЮВ", "ЮВ", "ЮЮВ", "Ю", "ЮЮЗ", "ЮЗ", "ЗЮЗ", "З", "ЗСЗ", "СЗ", "ССЗ")
    private val UK = listOf("Пн", "ПнПнСх", "ПнСх", "СхПнСх", "Сх", "СхПдСх", "ПдСх", "ПдПдСх", "Пд", "ПдПдЗх", "ПдЗх", "ЗхПдЗх", "Зх", "ЗхПнЗх", "ПнЗх", "ПнПнЗх")

    fun name(azDeg: Double): String {
        if (azDeg.isNaN()) return "—"
        val i = Math.round(Angles.wrap360(azDeg) / 22.5).toInt() % 16
        return tr(EN[i], RU[i], UK[i])
    }
}

internal fun hhmm(t: Instant, zone: ZoneId): String = DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(t)
