package starguide.core.plan

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.geoVector
import io.github.cosinekitty.astronomy.illumination
import starguide.core.i18n.L10n
import starguide.core.i18n.tr
import starguide.core.math.AltAz
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import starguide.core.optics.CameraLens
import starguide.core.optics.ExposureAdvisor
import starguide.core.optics.ExposurePlan
import starguide.core.optics.SkyBrightness
import starguide.core.sky.Body
import starguide.core.sky.SkyFrame
import starguide.core.sky.SkyModel
import starguide.core.sky.SkyPosition
import starguide.core.sky.toAeTime
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

/** Цель в списке лучших на ночь: оценка 0..100, пояснение на текущем языке, рекомендуемая камера и выдержка. */
data class RankedTarget(
    val target: Target,
    val visibility: Visibility,
    val score: Int,
    val reason: String,
    val lens: CameraLens?,
    val exposure: ExposurePlan?,
)

object TargetRanker {
    /** Порог высоты для окна видимости в списке: ниже 20° фактор высоты равен нулю. */
    private const val MIN_ALT = 20.0

    /**
     * Лучшие цели ночи. Для каждого шага тёмного времени: оценка часа × фактор высоты (0 ниже 20°, линейно до 1 на 40°)
     * × (1 − 0,6·близость Луны), близость = max(0, 1 − угол/60°)·освещённость (если Луна над горизонтом).
     * Оценка цели — лучший шаг; не снятым (нет в [shotIds]) ×1,15; трудным (сложность 3) при Бортле ≥ 6 ×0,5.
     * При равенстве выше идут более простые и яркие объекты. Цели с нулевой оценкой не попадают в список.
     */
    fun rank(
        sky: SkyModel,
        night: NightBounds,
        targets: List<Target>,
        hourly: List<HourScore>,
        lenses: List<CameraLens>,
        sky2: SkyBrightness,
        shotIds: Set<String>,
        limit: Int = 10,
        stepMin: Long = 15,
    ): List<RankedTarget> = rankOn(NightSky(sky, night, stepMin), targets, hourly, lenses, sky2, shotIds, limit)

    internal fun rankOn(
        ns: NightSky,
        targets: List<Target>,
        hourly: List<HourScore>,
        lenses: List<CameraLens>,
        skyB: SkyBrightness,
        shotIds: Set<String>,
        limit: Int,
    ): List<RankedTarget> {
        if (ns.obs == null || limit <= 0 || targets.isEmpty()) return emptyList()
        val obsIdx = ns.obsIndices
        if (obsIdx.isEmpty()) return emptyList()
        val hourScore = DoubleArray(ns.n)
        for (i in obsIdx) hourScore[i] = ns.hourScoreAt(i, hourly)
        if (obsIdx.none { hourScore[it] > 0.0 }) return emptyList()

        class Cand(val target: Target, val raDec: Pair<Double, Double>, val raw: Double, val bestI: Int, val prox: Double, val penalized: Boolean)

        val cands = ArrayList<Cand>()
        for (target in targets.distinctBy { it.id }) {
            val raDec = ns.raDecJ2000(target) ?: continue
            val isMoon = target is Target.Planet && target.body == Body.MOON
            var best = 0.0
            var bestAlt = -90.0
            var bestI = -1
            var bestProx = 0.0
            for (i in obsIdx) {
                val hs = hourScore[i]
                if (hs <= 0.0) continue
                val aa = ns.frames[i].altAz(raDec.first, raDec.second)
                if (aa.altDeg < MIN_ALT) continue
                val altF = ((aa.altDeg - MIN_ALT) / 20.0).coerceAtMost(1.0)
                val prox = if (isMoon || ns.moon[i].altDeg <= 0.0) 0.0 else {
                    val sep = Angles.separationDeg(Spherical.enu(aa.altDeg, aa.azDeg), ns.moonEnu[i])
                    maxOf(0.0, 1.0 - sep / 60.0) * ns.illumination
                }
                val s = hs * altF * (1.0 - 0.6 * prox)
                // при равной оценке лучше момент, когда цель выше
                if (s > best + 1e-6 || (s > 0.0 && s >= best - 1e-6 && aa.altDeg > bestAlt)) {
                    best = maxOf(best, s)
                    bestAlt = aa.altDeg
                    bestI = i
                    bestProx = prox
                }
            }
            if (bestI < 0) continue
            var raw = best
            if (target.id !in shotIds) raw *= 1.15
            val penalized = target is Target.Dso && target.dso.difficulty >= 3 && skyB.bortle >= 6
            if (penalized) raw *= 0.5
            if (raw < 0.5) continue
            cands += Cand(target, raDec, raw, bestI, bestProx, penalized)
        }

        val order = compareByDescending<Cand> { it.raw }
            .thenBy { c -> (c.target as? Target.Dso)?.dso?.difficulty ?: ns.planetDifficulty(c.target) }
            .thenBy { c -> (c.target as? Target.Dso)?.dso?.mag ?: ns.planetMagnitude(c.target) }
            .thenBy { it.target.id }
        return cands.sortedWith(order).take(limit).map { c ->
            val vis = ns.visibility(c.target, c.raDec, c.bestI)
            val lens = when {
                lenses.isEmpty() -> null
                c.target is Target.Dso -> ExposureAdvisor.bestLens(lenses, c.target.dso)
                else -> lenses.maxBy { it.equiv35mm }
            }
            val exposure = if (lens != null && c.target is Target.Dso) {
                val minutes = when (c.target.dso.difficulty) {
                    1 -> 10.0
                    2 -> 20.0
                    else -> 30.0
                }
                ExposureAdvisor.plan(lens, c.target.dso.decDeg, skyB, minutes)
            } else null
            RankedTarget(
                target = c.target, visibility = vis, score = c.raw.roundToInt().coerceIn(1, 100),
                reason = reason(ns, c.target, vis, c.prox, c.target.id !in shotIds, c.penalized),
                lens = lens, exposure = exposure,
            )
        }
    }

    private fun reason(ns: NightSky, target: Target, vis: Visibility, prox: Double, notShot: Boolean, penalized: Boolean): String {
        val parts = ArrayList<String>()
        val time = vis.best?.let { hhmm(it, ns.night.zone) } ?: "—"
        val alt = L10n.num(vis.bestAltDeg, 0)
        val dir = Compass.name(vis.bestAzDeg)
        parts += tr("best at $time, $alt° high ($dir)", "лучше всего в $time на высоте $alt° ($dir)", "найкраще о $time на висоті $alt° ($dir)")
        val sep = vis.moonSeparationDeg
        if (prox > 0.25 && sep != null) {
            val s = L10n.num(sep, 0)
            parts += tr("the Moon is close ($s°)", "Луна близко ($s°)", "Місяць близько ($s°)")
        } else if (ns.illumination > 0.5 && prox == 0.0 && ns.moonDownAt(vis.best)) {
            parts += tr("the Moon is below the horizon", "Луна под горизонтом", "Місяць під горизонтом")
        }
        if (target is Target.Planet) {
            parts += tr("short exposures at low ISO, longest lens", "короткая выдержка и низкий ISO, самый длинный объектив",
                "коротка витримка й низьке ISO, найдовший об'єктив")
        }
        if (notShot) parts += tr("not photographed yet", "ещё не снимали", "ще не знімали")
        if (penalized) parts += tr("faint for a light-polluted sky", "тусклый для засвеченного неба", "тьмяний для засвіченого неба")
        val text = parts.joinToString("; ")
        return text.replaceFirstChar { it.uppercaseChar() }
    }
}

/**
 * Небо ночи на сетке времени: поворот J2000 → горизонт, Солнце и Луна на каждом шаге — считаются один раз
 * и используются для всех целей (быстрое ранжирование и календарь).
 */
internal class NightSky(val sky: SkyModel, val night: NightBounds, stepMin: Long) {
    val obs: Pair<Instant, Instant>? = VisibilityCalc.observingInterval(night)
    val times: List<Instant> = VisibilityCalc.sampleTimes(night, obs, stepMin)
    val n: Int = times.size
    val frames: List<SkyFrame> = times.map(sky::frame)
    val sunAlt: DoubleArray = DoubleArray(n) { sky.body(Body.SUN, times[it], refraction = false).altDeg }
    val moon: List<SkyPosition> = times.map { sky.body(Body.MOON, it) }
    val moonEnu: List<Vec3> = moon.map { Spherical.enu(it.altDeg, it.azDeg) }
    val illumination: Double = sky.moonIllumination(VisibilityCalc.mid(night.windowStart, night.windowEnd))
    val obsIndices: List<Int> = if (obs == null) emptyList() else times.indices.filter { times[it] >= obs.first && times[it] <= obs.second }
    private val planetCache = HashMap<Body, Pair<Double, Double>>()
    private val magCache = HashMap<Body, Double>()

    /** Положение на эпоху J2000; для планет — на середину ночи (за ночь смещаются меньше градуса). */
    fun raDecJ2000(target: Target): Pair<Double, Double>? = when (target) {
        is Target.Dso -> target.dso.raDeg to target.dso.decDeg
        is Target.Planet -> if (target.body == Body.SUN) null else planetCache.getOrPut(target.body) {
            val t = VisibilityCalc.mid(night.windowStart, night.windowEnd).toAeTime()
            val v = geoVector(target.body.ae, t, Aberration.Corrected)
            Spherical.raDec(Vec3(v.x, v.y, v.z))
        }
    }

    /** Видимый блеск планеты на середину ночи (для упорядочивания равных по оценке целей). */
    fun planetMagnitude(target: Target): Double {
        val body = (target as? Target.Planet)?.body ?: return 99.0
        return magCache.getOrPut(body) {
            Night.safe { illumination(body.ae, VisibilityCalc.mid(night.windowStart, night.windowEnd).toAeTime()).mag } ?: 99.0
        }
    }

    /** Сложность для телефона: Уран — средне, Нептун — трудно, остальные — легко. */
    fun planetDifficulty(target: Target): Int = when ((target as? Target.Planet)?.body) {
        Body.URANUS -> 2
        Body.NEPTUNE -> 3
        else -> 1
    }

    /** Оценка часа на шаге [i]: тьма и Луна точно на этот момент, погодный множитель — из ближайшего часа [hourly]. */
    fun hourScoreAt(i: Int, hourly: List<HourScore>): Double {
        val dark = Scoring.darkness(sunAlt[i])
        val moonP = Scoring.moonPenalty(moon[i].altDeg, illumination)
        val astro = dark * (1.0 - 0.7 * moonP)
        return 100.0 * astro * weatherFactor(times[i], hourly)
    }

    fun moonDownAt(t: Instant?): Boolean {
        if (t == null) return false
        val i = times.indexOfFirst { it >= t }
        return i >= 0 && moon[i].altDeg < 0.0
    }

    fun visibility(target: Target, raDec: Pair<Double, Double>, bestI: Int): Visibility {
        val aa = frames.map { it.altAz(raDec.first, raDec.second) }
        val isMoon = target is Target.Planet && target.body == Body.MOON
        val pos: (Instant) -> AltAz = { t -> sky.frame(t).altAz(raDec.first, raDec.second) }
        val moonSep: (Instant) -> Double? = { t ->
            if (isMoon) null else {
                val i = times.indexOf(t)
                val m = if (i >= 0) moonEnu[i] else sky.body(Body.MOON, t).enu
                val p = if (i >= 0) aa[i] else pos(t)
                Angles.separationDeg(Spherical.enu(p.altDeg, p.azDeg), m)
            }
        }
        return VisibilityCalc.build(target.id, times, DoubleArray(n) { aa[it].altDeg }, DoubleArray(n) { aa[it].azDeg },
            obs, 20.0, bestI, pos, moonSep)
    }

    private fun weatherFactor(t: Instant, hourly: List<HourScore>): Double {
        val h = nearest(hourly, t) ?: return 1.0
        if (h.weather == null) return 1.0
        val astro = h.darkness * (1.0 - 0.7 * h.moonPenalty)
        return if (astro > 0.05) (h.score / (100.0 * astro)).coerceIn(0.0, 1.0) else h.cloudFactor ?: 1.0
    }

    private fun nearest(hourly: List<HourScore>, t: Instant): HourScore? {
        if (hourly.isEmpty()) return null
        var lo = 0
        var hi = hourly.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (hourly[mid].time < t) lo = mid + 1 else hi = mid
        }
        val c = listOfNotNull(hourly.getOrNull(lo - 1), hourly.getOrNull(lo)).minBy { Duration.between(it.time, t).abs() }
        return c.takeIf { Duration.between(it.time, t).abs() <= Duration.ofMinutes(45) }
    }
}
