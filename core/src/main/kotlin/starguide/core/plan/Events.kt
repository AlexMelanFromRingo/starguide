package starguide.core.plan

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.EclipseKind
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Vector
import io.github.cosinekitty.astronomy.angleFromSun
import io.github.cosinekitty.astronomy.elongation
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.geoVector
import io.github.cosinekitty.astronomy.illumination
import io.github.cosinekitty.astronomy.nextLocalSolarEclipse
import io.github.cosinekitty.astronomy.nextLunarEclipse
import io.github.cosinekitty.astronomy.nextMoonQuarter
import io.github.cosinekitty.astronomy.rotationEqjEqd
import io.github.cosinekitty.astronomy.searchLocalSolarEclipse
import io.github.cosinekitty.astronomy.searchLunarEclipse
import io.github.cosinekitty.astronomy.searchMaxElongation
import io.github.cosinekitty.astronomy.searchMoonQuarter
import io.github.cosinekitty.astronomy.searchRelativeLongitude
import io.github.cosinekitty.astronomy.seasons
import io.github.cosinekitty.astronomy.siderealTime
import starguide.core.i18n.L10n
import starguide.core.i18n.tr
import starguide.core.math.Spherical
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.sky.refractionDeg
import starguide.core.sky.toAeTime
import starguide.core.sky.toInstant
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import io.github.cosinekitty.astronomy.Body as AeBody
import io.github.cosinekitty.astronomy.Visibility as AeVisibility

enum class EventKind { NEW_MOON, FIRST_QUARTER, FULL_MOON, LAST_QUARTER, METEOR_SHOWER, OPPOSITION, ELONGATION, LUNAR_ECLIPSE, SOLAR_ECLIPSE, CONJUNCTION, MILKY_WAY_SEASON, SEASON }

/**
 * Небесное событие. [title] и [detail] — на языке, который был текущим при поиске; [importance] 1..3;
 * [targetId] — связанный объект ("BODY:JUPITER", "GC"), если есть.
 */
data class SkyEvent(
    val kind: EventKind,
    val time: Instant,
    val title: String,
    val detail: String,
    val importance: Int,
    val targetId: String? = null,
)

object EventFinder {
    /** Центр Галактики (Sgr A*), J2000. */
    private const val GC_RA = 266.4168
    private const val GC_DEC = -29.0078

    /** Все события в [from]…[to], по времени. Не бросает исключений: сбой одного вида событий не мешает остальным. */
    fun find(loc: GeoLocation, from: Instant, to: Instant): List<SkyEvent> {
        if (to <= from) return emptyList()
        val sky = SkyModel(loc)
        val observer = Observer(loc.latDeg, loc.lonDeg, loc.heightM)
        val out = ArrayList<SkyEvent>()
        fun add(block: () -> List<SkyEvent>) {
            Night.safe(block)?.let(out::addAll)
        }
        add { moonQuarters(from, to) }
        add { meteorShowers(sky, loc, from, to) }
        add { oppositions(from, to) }
        add { elongations(from, to) }
        add { lunarEclipses(sky, from, to) }
        add { solarEclipses(observer, from, to) }
        add { conjunctions(from, to) }
        add { milkyWaySeason(loc, observer, from, to) }
        add { seasonEvents(loc, from, to) }
        return out.filter { it.time >= from && it.time <= to }.sortedWith(compareBy<SkyEvent>({ it.time }, { it.kind.ordinal }))
    }

    // ----- Луна -----

    private fun moonQuarters(from: Instant, to: Instant): List<SkyEvent> {
        val out = ArrayList<SkyEvent>()
        var mq = searchMoonQuarter(from.toAeTime())
        while (mq.time.toInstant() <= to) {
            val t = mq.time.toInstant()
            out += when (mq.quarter) {
                0 -> SkyEvent(EventKind.NEW_MOON, t, tr("New Moon", "Новолуние", "Молодик"),
                    tr("The darkest nights of the month — the best time for galaxies and nebulae.",
                        "Самые тёмные ночи месяца — лучшее время для галактик и туманностей.",
                        "Найтемніші ночі місяця — найкращий час для галактик і туманностей."), 2, Body.MOON.id)
                1 -> SkyEvent(EventKind.FIRST_QUARTER, t, tr("First quarter", "Первая четверть", "Перша чверть"),
                    tr("The Moon sets around midnight — the second half of the night is dark.",
                        "Луна заходит около полуночи — вторая половина ночи тёмная.",
                        "Місяць заходить близько півночі — друга половина ночі темна."), 1, Body.MOON.id)
                2 -> SkyEvent(EventKind.FULL_MOON, t, tr("Full Moon", "Полнолуние", "Повня"),
                    tr("The Moon is up all night — shoot the Moon itself, planets and bright clusters.",
                        "Луна светит всю ночь — снимайте саму Луну, планеты и яркие скопления.",
                        "Місяць світить усю ніч — знімайте сам Місяць, планети та яскраві скупчення."), 2, Body.MOON.id)
                else -> SkyEvent(EventKind.LAST_QUARTER, t, tr("Last quarter", "Последняя четверть", "Остання чверть"),
                    tr("The Moon rises around midnight — the evening is dark.",
                        "Луна восходит около полуночи — вечер тёмный.",
                        "Місяць сходить близько півночі — вечір темний."), 1, Body.MOON.id)
            }
            mq = nextMoonQuarter(mq)
        }
        return out
    }

    // ----- метеорные потоки -----

    private fun meteorShowers(sky: SkyModel, loc: GeoLocation, from: Instant, to: Instant): List<SkyEvent> {
        val out = ArrayList<SkyEvent>()
        for (year in from.atZone(ZoneOffset.UTC).year..to.atZone(ZoneOffset.UTC).year) {
            for (s in MeteorShowers.ALL) {
                val t = MeteorShowers.peakTime(s, year)
                if (t < from || t > to) continue
                val illum = sky.moonIllumination(t)
                val p = Scoring.pct(illum)
                val radiantMaxAlt = 90.0 - abs(loc.latDeg - s.radiantDecDeg)
                var importance = when {
                    s.zhr >= 80 -> 3
                    s.zhr >= 20 -> 2
                    else -> 1
                }
                val extra = StringBuilder()
                when {
                    radiantMaxAlt <= 0.0 -> {
                        importance = 1
                        extra.append(' ').append(tr("The radiant doesn't rise at your latitude.", "На вашей широте радиант не восходит.", "На вашій широті радіант не сходить."))
                    }
                    radiantMaxAlt < 25.0 -> {
                        importance--
                        extra.append(' ').append(tr("The radiant stays low — expect fewer meteors.", "Радиант невысоко — метеоров будет меньше.", "Радіант невисоко — метеорів буде менше."))
                    }
                }
                if (illum > 0.6) {
                    importance--
                    extra.append(' ').append(tr("Moonlight will hide faint meteors.", "Лунный свет скроет слабые метеоры.", "Місячне світло приховає слабкі метеори."))
                }
                val zhr = s.zhr
                val inEn = s.radiantIn.en
                val inRu = s.radiantIn.ru
                val inUk = s.radiantIn.uk
                out += SkyEvent(
                    EventKind.METEOR_SHOWER, t,
                    tr("${s.names.en} meteor shower peak", "Пик метеорного потока ${s.names.ru}", "Пік метеорного потоку ${s.names.uk}"),
                    tr("Up to $zhr meteors per hour (ZHR) at the peak; the radiant is $inEn. The Moon is $p lit.",
                        "До $zhr метеоров в час (ZHR) в пик; радиант $inRu. Луна освещена на $p.",
                        "До $zhr метеорів на годину (ZHR) у пік; радіант $inUk. Місяць освітлений на $p.") + extra,
                    importance.coerceIn(1, 3),
                )
            }
        }
        return out
    }

    // ----- планеты -----

    private fun oppositions(from: Instant, to: Instant): List<SkyEvent> {
        val out = ArrayList<SkyEvent>()
        for (body in listOf(Body.MARS, Body.JUPITER, Body.SATURN, Body.URANUS, Body.NEPTUNE)) {
            var t = from
            while (true) {
                val r = searchRelativeLongitude(body.ae, 0.0, t.toAeTime()).toInstant()
                if (r > to) break
                val mag = magnitude(illumination(body.ae, r.toAeTime()).mag)
                val n = body.names
                out += SkyEvent(
                    EventKind.OPPOSITION, r,
                    tr("${n.en} at opposition", "${n.ru} в противостоянии", "${n.uk} у протистоянні"),
                    tr("Closest and brightest of the year and visible all night: magnitude $mag.",
                        "Ближе и ярче всего за год, виден всю ночь: блеск ${mag}m.",
                        "Найближче й найяскравіше за рік, видно всю ніч: блиск ${mag}m."),
                    if (body == Body.URANUS || body == Body.NEPTUNE) 1 else 3, body.id,
                )
                t = r.plus(Duration.ofDays(30))
            }
        }
        return out
    }

    private fun elongations(from: Instant, to: Instant): List<SkyEvent> {
        val out = ArrayList<SkyEvent>()
        for (body in listOf(Body.MERCURY, Body.VENUS)) {
            var t = from
            while (true) {
                val e = searchMaxElongation(body.ae, t.toAeTime())
                val r = e.time.toInstant()
                if (r > to) break
                val a = L10n.num(e.elongation, 0)
                val n = body.names
                val evening = e.visibility == AeVisibility.Evening
                out += SkyEvent(
                    EventKind.ELONGATION, r,
                    if (evening) tr("${n.en} at greatest evening elongation", "${n.ru}: наибольшая вечерняя элонгация", "${n.uk}: найбільша вечірня елонгація")
                    else tr("${n.en} at greatest morning elongation", "${n.ru}: наибольшая утренняя элонгация", "${n.uk}: найбільша ранкова елонгація"),
                    if (evening) tr("$a° from the Sun — look low in the west after sunset.", "$a° от Солнца — ищите низко на западе после заката.", "$a° від Сонця — шукайте низько на заході після заходу Сонця.")
                    else tr("$a° from the Sun — look low in the east before sunrise.", "$a° от Солнца — ищите низко на востоке перед рассветом.", "$a° від Сонця — шукайте низько на сході перед світанком."),
                    2, body.id,
                )
                t = r.plus(Duration.ofDays(10))
            }
        }
        return out
    }

    private fun conjunctions(from: Instant, to: Instant): List<SkyEvent> {
        val planets = Body.PLANETS
        val start = from.minus(Duration.ofDays(1))
        val days = Duration.between(start, to).toDays().toInt() + 2
        val times = List(days + 1) { start.plus(Duration.ofDays(it.toLong())) }
        val dirs = times.map { t -> planets.map { unit(geoVector(it.ae, t.toAeTime(), Aberration.Corrected)) } }
        val out = ArrayList<SkyEvent>()
        for (i in planets.indices) for (j in i + 1 until planets.size) {
            val s = DoubleArray(times.size) { k -> angle(dirs[k][i], dirs[k][j]) }
            for (k in 1 until times.size - 1) {
                if (!(s[k] < s[k - 1] && s[k] <= s[k + 1] && s[k] < 4.0)) continue
                val a = planets[i]
                val b = planets[j]
                val tMin = minimize(times[k - 1], times[k + 1]) { t -> separation(a, b, t) }
                val sep = separation(a, b, tMin)
                if (sep >= 3.0 || tMin < from || tMin > to) continue
                val elong = angleFromSun(a.ae, tMin.toAeTime())
                if (elong < 12.0) continue // у Солнца — не видно
                val whenTxt = when {
                    elong > 120.0 -> tr("most of the night", "большую часть ночи", "більшу частину ночі")
                    elongation(a.ae, tMin.toAeTime()).visibility == AeVisibility.Evening -> tr("in the evening", "вечером", "увечері")
                    else -> tr("before dawn", "перед рассветом", "перед світанком")
                }
                val sepTxt = L10n.num(sep, 1)
                val eTxt = L10n.num(elong, 0)
                val faint = a == Body.URANUS || a == Body.NEPTUNE || b == Body.URANUS || b == Body.NEPTUNE
                out += SkyEvent(
                    EventKind.CONJUNCTION, tMin,
                    tr("${a.names.en} and ${b.names.en}: close conjunction", "${a.names.ru} и ${b.names.ru}: тесное сближение", "${a.names.uk} і ${b.names.uk}: тісне зближення"),
                    tr("$sepTxt° apart and $eTxt° from the Sun; look $whenTxt.", "Расстояние $sepTxt°, $eTxt° от Солнца; смотрите $whenTxt.", "Відстань $sepTxt°, $eTxt° від Сонця; дивіться $whenTxt."),
                    when {
                        faint -> 1
                        sep < 1.0 -> 3
                        else -> 2
                    },
                    a.id,
                )
            }
        }
        return out
    }

    // ----- затмения -----

    private fun lunarEclipses(sky: SkyModel, from: Instant, to: Instant): List<SkyEvent> {
        val out = ArrayList<SkyEvent>()
        var e = searchLunarEclipse(from.toAeTime())
        while (e.peak.toInstant() <= to) {
            val peak = e.peak.toInstant()
            val sd = if (e.sdPartial > 0.0) e.sdPartial else e.sdPenum
            val altPeak = sky.body(Body.MOON, peak).altDeg
            val altEdges = listOf(-sd, sd).map { sky.body(Body.MOON, peak.plusSeconds((it * 60).toLong())).altDeg }
            val visibleAtPeak = altPeak > 0.0
            val visible = visibleAtPeak || altEdges.any { it > 0.0 }
            val title = when (e.kind) {
                EclipseKind.Total -> tr("Total lunar eclipse", "Полное лунное затмение", "Повне місячне затемнення")
                EclipseKind.Partial -> tr("Partial lunar eclipse", "Частное лунное затмение", "Часткове місячне затемнення")
                else -> tr("Penumbral lunar eclipse", "Полутеневое лунное затмение", "Півтіньове місячне затемнення")
            }
            val alt = L10n.num(altPeak, 0)
            val detail = when {
                visibleAtPeak -> tr("Visible from your location: at maximum the Moon is $alt° above the horizon.",
                    "Видно из вашего места: в максимум Луна на высоте $alt°.",
                    "Видно з вашого місця: у максимумі Місяць на висоті $alt°.")
                visible -> tr("Partly visible from your location: at maximum the Moon is below the horizon.",
                    "Видно частично: в максимум Луна под горизонтом.",
                    "Видно частково: у максимумі Місяць під горизонтом.")
                else -> tr("Not visible from your location: the Moon is below the horizon.",
                    "Из вашего места не видно: Луна под горизонтом.",
                    "З вашого місця не видно: Місяць під горизонтом.")
            }
            val importance = when {
                !visible -> 1
                e.kind == EclipseKind.Total -> 3
                e.kind == EclipseKind.Partial -> 2
                else -> 1
            }
            out += SkyEvent(EventKind.LUNAR_ECLIPSE, peak, title, detail, importance, Body.MOON.id)
            e = nextLunarEclipse(e.peak)
        }
        return out
    }

    private fun solarEclipses(observer: Observer, from: Instant, to: Instant): List<SkyEvent> {
        val out = ArrayList<SkyEvent>()
        var e = searchLocalSolarEclipse(from.toAeTime(), observer)
        while (e.peak.time.toInstant() <= to) {
            val visible = maxOf(e.partialBegin.altitude, e.peak.altitude, e.partialEnd.altitude) > 0.0
            // если в максимум Солнце под горизонтом — считаем, сколько диска закрыто, пока Солнце ещё (уже) видно
            val coverage = if (e.peak.altitude > 0.0) e.obscuration else visibleObscuration(observer, e.partialBegin.time.toInstant(), e.partialEnd.time.toInstant())
            if (visible && coverage > 0.005) {
                val p = Scoring.pct(coverage)
                val title = when (e.kind) {
                    EclipseKind.Total -> tr("Total solar eclipse", "Полное солнечное затмение", "Повне сонячне затемнення")
                    EclipseKind.Annular -> tr("Annular solar eclipse", "Кольцеобразное солнечное затмение", "Кільцеподібне сонячне затемнення")
                    else -> tr("Partial solar eclipse", "Частное солнечное затмение", "Часткове сонячне затемнення")
                }
                var detail = tr("Up to $p of the Sun's disc will be covered. Never look at the Sun without a certified solar filter!",
                    "Будет закрыто до $p диска Солнца. Не смотрите на Солнце без сертифицированного солнечного фильтра!",
                    "Буде закрито до $p диска Сонця. Не дивіться на Сонце без сертифікованого сонячного фільтра!")
                if (e.peak.altitude <= 0.0) {
                    detail += " " + tr("Only part of it is visible: the Sun is below the horizon at maximum.",
                        "Видно только часть: в максимум Солнце под горизонтом.",
                        "Видно лише частину: у максимумі Сонце під горизонтом.")
                }
                val importance = when {
                    e.peak.altitude <= 0.0 -> if (coverage >= 0.2) 2 else 1
                    coverage >= 0.2 -> 3
                    else -> 2
                }
                out += SkyEvent(EventKind.SOLAR_ECLIPSE, e.peak.time.toInstant(), title, detail, importance, Body.SUN.id)
            }
            e = nextLocalSolarEclipse(e.peak.time, observer)
        }
        return out
    }

    /** Наибольшая доля диска Солнца, закрытая Луной, пока верхний край Солнца над горизонтом (шаг 2 мин). */
    private fun visibleObscuration(observer: Observer, from: Instant, to: Instant): Double {
        var best = 0.0
        var t = from
        while (!t.isAfter(to)) {
            val time = t.toAeTime()
            val sun = equator(io.github.cosinekitty.astronomy.Body.Sun, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
            val moon = equator(io.github.cosinekitty.astronomy.Body.Moon, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
            val rs = asin(SUN_RADIUS_KM / (sun.dist * KM_PER_AU))
            val rm = asin(MOON_RADIUS_KM / (moon.dist * KM_PER_AU))
            val hor = io.github.cosinekitty.astronomy.horizon(time, observer, sun.ra, sun.dec, io.github.cosinekitty.astronomy.Refraction.Normal)
            if (hor.altitude + Math.toDegrees(rs) > 0.0) {
                val d = Math.toRadians(Spherical.separationDeg(sun.ra * 15.0, sun.dec, moon.ra * 15.0, moon.dec))
                best = maxOf(best, diskOverlapFraction(rs, rm, d))
            }
            t = t.plusSeconds(120)
        }
        return best
    }

    /** Доля площади круга радиуса [r1], перекрытая кругом радиуса [r2] при расстоянии центров [d] (малые углы). */
    internal fun diskOverlapFraction(r1: Double, r2: Double, d: Double): Double {
        if (d >= r1 + r2) return 0.0
        if (d <= abs(r1 - r2)) return if (r2 >= r1) 1.0 else (r2 * r2) / (r1 * r1)
        val a1 = r1 * r1 * acos(((d * d + r1 * r1 - r2 * r2) / (2 * d * r1)).coerceIn(-1.0, 1.0))
        val a2 = r2 * r2 * acos(((d * d + r2 * r2 - r1 * r1) / (2 * d * r2)).coerceIn(-1.0, 1.0))
        val k = 0.5 * kotlin.math.sqrt(((-d + r1 + r2) * (d + r1 - r2) * (d - r1 + r2) * (d + r1 + r2)).coerceAtLeast(0.0))
        return ((a1 + a2 - k) / (Math.PI * r1 * r1)).coerceIn(0.0, 1.0)
    }

    private const val SUN_RADIUS_KM = 695_700.0
    private const val MOON_RADIUS_KM = 1_737.4
    private const val KM_PER_AU = 149_597_870.7

    // ----- Млечный Путь и сезоны -----

    /** Сезон ядра Млечного Пути: первая и последняя ночь года, когда центр Галактики выше 10° при Солнце ниже −18°. */
    private fun milkyWaySeason(loc: GeoLocation, observer: Observer, from: Instant, to: Instant): List<SkyEvent> {
        val out = ArrayList<SkyEvent>()
        for (year in from.atZone(ZoneOffset.UTC).year..to.atZone(ZoneOffset.UTC).year) {
            val midYear = Instant.parse("%04d-07-01T00:00:00Z".format(year)).toAeTime()
            val gcEqj = Spherical.eqj(GC_RA, GC_DEC)
            val gcEqd = rotationEqjEqd(midYear).rotate(Vector(gcEqj.x, gcEqj.y, gcEqj.z, midYear)).toEquatorial()
            var first: Instant? = null
            var last: Instant? = null
            var day = LocalDate.of(year, 1, 1)
            while (day.year == year) {
                val r = gcInDarkness(loc, observer, day, gcEqd.ra, gcEqd.dec)
                if (r != null) {
                    if (first == null) first = r.first
                    last = r.second
                }
                day = day.plusDays(1)
            }
            if (first != null && first >= from && first <= to) {
                out += SkyEvent(EventKind.MILKY_WAY_SEASON, first,
                    tr("Milky Way core season begins", "Начало сезона ядра Млечного Пути", "Початок сезону ядра Чумацького Шляху"),
                    tr("The galactic centre climbs above 10° in full darkness — before dawn at first, later in the evening.",
                        "Центр Галактики поднимается выше 10° в полной темноте — сначала перед рассветом, позже и вечером.",
                        "Центр Галактики піднімається вище 10° у повній темряві — спершу перед світанком, згодом і ввечері."),
                    2, "GC")
            }
            if (last != null && last >= from && last <= to && last != first) {
                out += SkyEvent(EventKind.MILKY_WAY_SEASON, last,
                    tr("Milky Way core season ends", "Конец сезона ядра Млечного Пути", "Кінець сезону ядра Чумацького Шляху"),
                    tr("The last nights when the galactic centre is above 10° in full darkness — low in the evening.",
                        "Последние ночи, когда центр Галактики выше 10° в полной темноте, — вечером, невысоко.",
                        "Останні ночі, коли центр Галактики вище 10° у повній темряві, — увечері, невисоко."),
                    2, "GC")
            }
        }
        return out
    }

    /** Первый и последний момент ночи [day] (шаг 10 мин), когда центр Галактики выше 10° и Солнце ниже −18°. */
    private fun gcInDarkness(loc: GeoLocation, observer: Observer, day: LocalDate, gcRaH: Double, gcDec: Double): Pair<Instant, Instant>? {
        val t0 = day.atTime(12, 0).toInstant(ZoneOffset.UTC).minusSeconds((loc.lonDeg / 15.0 * 3600).toLong())
        val sun = equator(AeBody.Sun, t0.plus(Duration.ofHours(12)).toAeTime(), observer, EquatorEpoch.OfDate, Aberration.Corrected)
        val gast0 = siderealTime(t0.toAeTime())
        val phi = Math.toRadians(loc.latDeg)
        val sinPhi = sin(phi)
        val cosPhi = cos(phi)
        fun alt(haHours: Double, decDeg: Double): Double {
            val d = Math.toRadians(decDeg)
            return Math.toDegrees(asin((sinPhi * sin(d) + cosPhi * cos(d) * cos(Math.toRadians(haHours * 15.0))).coerceIn(-1.0, 1.0)))
        }
        var first: Instant? = null
        var last: Instant? = null
        for (k in 0 until 144) {
            val hours = k / 6.0
            val lst = gast0 + hours * 1.00273790935 + loc.lonDeg / 15.0
            if (alt(lst - sun.ra, sun.dec) > -18.0) continue
            val g = alt(lst - gcRaH, gcDec)
            if (g + refractionDeg(g) < 10.0) continue
            val t = t0.plusSeconds(k * 600L)
            if (first == null) first = t
            last = t
        }
        return if (first != null) first to last!! else null
    }

    private fun seasonEvents(loc: GeoLocation, from: Instant, to: Instant): List<SkyEvent> {
        val north = loc.latDeg >= 0.0
        val spring = { tr("Spring equinox", "Весеннее равноденствие", "Весняне рівнодення") }
        val autumn = { tr("Autumn equinox", "Осеннее равноденствие", "Осіннє рівнодення") }
        val summer = { tr("Summer solstice", "Летнее солнцестояние", "Літнє сонцестояння") }
        val winter = { tr("Winter solstice", "Зимнее солнцестояние", "Зимове сонцестояння") }
        val equal = { tr("Day and night are about equal.", "День и ночь примерно равны.", "День і ніч приблизно рівні.") }
        val shortest = { tr("The shortest night of the year.", "Самая короткая ночь в году.", "Найкоротша ніч у році.") }
        val longest = { tr("The longest night of the year.", "Самая длинная ночь в году.", "Найдовша ніч у році.") }
        val out = ArrayList<SkyEvent>()
        for (year in from.atZone(ZoneOffset.UTC).year..to.atZone(ZoneOffset.UTC).year) {
            val s = seasons(year)
            out += SkyEvent(EventKind.SEASON, s.marchEquinox.toInstant(), if (north) spring() else autumn(), equal(), 1)
            out += SkyEvent(EventKind.SEASON, s.juneSolstice.toInstant(), if (north) summer() else winter(), if (north) shortest() else longest(), 1)
            out += SkyEvent(EventKind.SEASON, s.septemberEquinox.toInstant(), if (north) autumn() else spring(), equal(), 1)
            out += SkyEvent(EventKind.SEASON, s.decemberSolstice.toInstant(), if (north) winter() else summer(), if (north) longest() else shortest(), 1)
        }
        return out
    }

    // ----- геометрия -----

    private fun unit(v: Vector): DoubleArray {
        val n = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        return doubleArrayOf(v.x / n, v.y / n, v.z / n)
    }

    private fun angle(a: DoubleArray, b: DoubleArray): Double =
        Math.toDegrees(acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1.0, 1.0)))

    private fun separation(a: Body, b: Body, t: Instant): Double {
        val time = t.toAeTime()
        return angle(unit(geoVector(a.ae, time, Aberration.Corrected)), unit(geoVector(b.ae, time, Aberration.Corrected)))
    }

    private fun minimize(a: Instant, b: Instant, f: (Instant) -> Double): Instant {
        val g = 0.6180339887498949
        var lo = a.toEpochMilli().toDouble()
        var hi = b.toEpochMilli().toDouble()
        fun v(x: Double) = f(Instant.ofEpochMilli(x.toLong()))
        var x1 = hi - g * (hi - lo)
        var x2 = lo + g * (hi - lo)
        var f1 = v(x1)
        var f2 = v(x2)
        repeat(30) {
            if (f1 > f2) {
                lo = x1; x1 = x2; f1 = f2; x2 = lo + g * (hi - lo); f2 = v(x2)
            } else {
                hi = x2; x2 = x1; f2 = f1; x1 = hi - g * (hi - lo); f1 = v(x1)
            }
        }
        return Instant.ofEpochMilli(((lo + hi) / 2).toLong())
    }

    private fun magnitude(m: Double): String = L10n.num(m, 1).replace('-', '−')
}
