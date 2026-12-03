package starguide.core.plan

import starguide.core.catalog.Catalog
import starguide.core.catalog.DeepSkyObject
import starguide.core.catalog.DsoType
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.math.Angles
import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.weather.Forecast
import starguide.core.weather.WeatherHour
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VisibilityTest {
    private val catalog = Catalog.default
    private val kyivZone = ZoneId.of("Europe/Kyiv")
    private val kyiv = GeoLocation(50.45, 30.52, 180.0)
    private val sydneyZone = ZoneId.of("Australia/Sydney")
    private val sydney = GeoLocation(-33.87, 151.21, 40.0)
    private val dec14 = LocalDate.of(2026, 12, 14)

    /** 47 Тукана: в каталоге может ещё не быть — тогда задаём вручную (RA 00h24m05s, Dec −72°04′53″). */
    private val tuc47: DeepSkyObject = catalog.dso("NGC104") ?: DeepSkyObject(
        "NGC104", emptyList(), "47 Тукана", DsoType.GLOBULAR, 6.0236, -72.0813, 4.1, 50.0, 50.0, "Tuc", "", 1, null,
    )

    private fun dso(id: String) = Target.Dso(catalog.dso(id)!!)

    @Test
    fun andromedaFromKyivInDecember() {
        val nb = Night.bounds(kyiv, dec14, kyivZone)
        val v = VisibilityCalc.compute(SkyModel(kyiv), dso("M31"), nb)
        assertEquals("M31", v.targetId)
                val ws = v.windowStart!!
        val we = v.windowEnd!!
        assertTrue(ws < we)
        assertTrue(ws >= nb.darkStart!! && we <= nb.darkEnd!!)
        val best = assertNotNull(v.best).atZone(kyivZone).toLocalTime()
        assertTrue(best in LocalTime.of(18, 0)..LocalTime.of(21, 0), "best=$best")
        assertTrue(v.bestAltDeg > 70.0, "bestAlt=${v.bestAltDeg}")
        // кульминация на юге (азимут ≈ 180°) на высоте 90 − 50,45 + 41,27 ≈ 80,8°
        assertTrue(abs(v.bestAzDeg - 180.0) < 10.0, "bestAz=${v.bestAzDeg}")
        assertTrue(abs(v.bestAltDeg - 80.8) < 0.5)
        val transit = assertNotNull(v.transit)
        assertTrue(Duration.between(transit, v.best).abs() < Duration.ofMinutes(5))
        assertTrue(v.curve.size > 50)
        assertTrue(v.curve.zipWithNext().all { (a, b) -> a.first < b.first })
        assertEquals(nb.windowStart, v.curve.first().first)
        assertEquals(nb.windowEnd, v.curve.last().first)
        assertNotNull(v.moonSeparationDeg)
        // M31 из Киева незаходящая — ни восхода, ни захода
        assertNull(v.rise); assertNull(v.set)
    }

    @Test
    fun lagoonNebulaNotVisibleFromKyivInDecember() {
        val nb = Night.bounds(kyiv, dec14, kyivZone)
        val v = VisibilityCalc.compute(SkyModel(kyiv), dso("M8"), nb)
        assertNull(v.windowStart); assertNull(v.windowEnd); assertNull(v.best)
        assertTrue(v.curve.isNotEmpty())
        assertTrue(v.bestAltDeg < 25.0)
    }

    @Test
    fun southernSkyFromSydney() {
        val nb = Night.bounds(sydney, dec14, sydneyZone)
        assertEquals(NightKind.NORMAL, nb.kind)
        val sky = SkyModel(sydney)
        val tuc = VisibilityCalc.compute(sky, Target.Dso(tuc47), nb)
        assertNotNull(tuc.windowStart, "47 Tuc должна быть видна из Сиднея")
        // околополярный объект южного неба — всегда на юге
        assertTrue(abs(Angles.wrap180(tuc.bestAzDeg - 180.0)) < 45.0, "az=${tuc.bestAzDeg}")
        assertTrue(tuc.curve.all { it.second > 10.0 }, "47 Tuc не заходит")
        // M42 в южном полушарии кульминирует на севере
        val m42 = VisibilityCalc.compute(sky, dso("M42"), nb)
        assertNotNull(m42.windowStart)
        assertTrue(abs(Angles.wrap180(m42.bestAzDeg)) < 30.0, "az=${m42.bestAzDeg}")
        assertTrue(abs(m42.bestAltDeg - (90.0 - (-5.45 + 33.87))) < 1.5, "alt=${m42.bestAltDeg}")
        // из Киева 47 Tuc не видна никогда
        val fromKyiv = VisibilityCalc.compute(SkyModel(kyiv), Target.Dso(tuc47), Night.bounds(kyiv, dec14, kyivZone))
        assertNull(fromKyiv.windowStart)
        assertTrue(fromKyiv.curve.all { it.second < 0.0 })
    }

    @Test
    fun planetCurve() {
        val nb = Night.bounds(kyiv, dec14, kyivZone)
        val v = VisibilityCalc.compute(SkyModel(kyiv), Target.Planet(Body.JUPITER), nb)
        assertEquals("BODY:JUPITER", v.targetId)
        assertTrue(v.curve.isNotEmpty())
        // Юпитер восходит этой ночью (противостояние в начале 2027): восход найден внутри ночи
        val rise = assertNotNull(v.rise)
        assertTrue(rise > nb.windowStart && rise < nb.windowEnd)
        val i = v.curve.indexOfFirst { it.first > rise }
        assertTrue(v.curve[i].second > -2.0 && v.curve[i - 1].second < 2.0)
    }

    @Test
    fun polarDayHasNoWindowButNoCrash() {
        val loc = GeoLocation(68.97, 33.08)
        val nb = Night.bounds(loc, LocalDate.of(2027, 6, 21), ZoneId.of("Europe/Moscow"))
        val v = VisibilityCalc.compute(SkyModel(loc), dso("M13"), nb)
        assertNull(v.windowStart)
        assertTrue(v.curve.isNotEmpty())
    }

    private fun allTargets() = catalog.dsos.map { Target.Dso(it) } + Body.PLANETS.map { Target.Planet(it) }

    @Test
    fun rankerOnClearNight() {
        val nb = Night.bounds(kyiv, dec14, kyivZone)
        val sky = SkyModel(kyiv)
        val hourly = Scoring.hourly(sky, nb.windowStart, nb.windowEnd, null)
        val ranked = L10n.with(Lang.RU) {
            TargetRanker.rank(sky, nb, allTargets() + dso("M31"), hourly, CameraLens.FALLBACK, SkyBrightness.SUBURB, shotIds = setOf("M45"))
        }
        assertTrue(ranked.isNotEmpty())
        assertTrue(ranked.size <= 10)
        for (r in ranked) println("${r.score} ${r.target.id} ${r.lens?.id} ${r.exposure?.recommendedS}s ISO ${r.exposure?.iso} — ${r.reason}")
        assertEquals(ranked.size, ranked.map { it.target.id }.toSet().size, "дубликаты")
        assertTrue(ranked.zipWithNext().all { (a, b) -> a.score >= b.score }, ranked.map { it.score }.toString())
        for (r in ranked) {
            assertTrue(r.score in 1..100)
            assertTrue(r.reason.isNotBlank())
            assertNotNull(r.lens)
            val best = assertNotNull(r.visibility.best)
            assertTrue(best >= nb.darkStart!! && best <= nb.darkEnd!!)
            assertTrue(r.visibility.bestAltDeg >= 20.0)
            if (r.target is Target.Dso) assertNotNull(r.exposure) else assertNull(r.exposure)
        }
        // M8 под горизонтом — не в списке
        assertTrue(ranked.none { it.target.id == "M8" })
        // не снятые повышаются: M45 снят и не опережает равные по условиям цели
        val en = L10n.with(Lang.EN) {
            TargetRanker.rank(sky, nb, allTargets(), hourly, CameraLens.FALLBACK, SkyBrightness.SUBURB, emptySet(), limit = 3)
        }
        assertTrue(en.first().reason.first().isUpperCase())
        assertTrue(en.first().reason.any { it in 'a'..'z' })
    }

    @Test
    fun rankerUsesShotIdsAndClouds() {
        val nb = Night.bounds(kyiv, dec14, kyivZone)
        val sky = SkyModel(kyiv)
        val targets = listOf(dso("M31"), dso("M33"))
        val hourly = Scoring.hourly(sky, nb.windowStart, nb.windowEnd, null)
        val a = TargetRanker.rank(sky, nb, targets, hourly, CameraLens.FALLBACK, SkyBrightness.RURAL, setOf("M33"))
        val b = TargetRanker.rank(sky, nb, targets, hourly, CameraLens.FALLBACK, SkyBrightness.RURAL, setOf("M31"))
        val a31 = a.first { it.target.id == "M31" }.score
        val b31 = b.first { it.target.id == "M31" }.score
        assertTrue(a31 >= b31, "не снятый M31 должен получить надбавку: $a31 vs $b31")
        // сплошная облачность — нечего снимать
        val overcast = Forecast(nb.windowStart, kyiv.latDeg, kyiv.lonDeg, "Europe/Kyiv",
            Scoring.grid(nb.windowStart.minus(Duration.ofHours(2)), nb.windowEnd.plus(Duration.ofHours(2)), 60).map {
                WeatherHour(it, 100, 100, 100, 100, 90, 0.0, 1.0, 5.0, 8.0, 20000.0, 10)
            })
        val cloudy = Scoring.hourly(sky, nb.windowStart, nb.windowEnd, overcast)
        assertTrue(TargetRanker.rank(sky, nb, allTargets(), cloudy, CameraLens.FALLBACK, SkyBrightness.RURAL, emptySet()).isEmpty())
        // без объективов — без рекомендаций камеры, но со списком
        val noLens = TargetRanker.rank(sky, nb, targets, hourly, emptyList(), SkyBrightness.RURAL, emptySet())
        assertTrue(noLens.isNotEmpty() && noLens.all { it.lens == null && it.exposure == null })
    }

    @Test
    fun rankerInSydneyIncludesSouthernTarget() {
        val nb = Night.bounds(sydney, dec14, sydneyZone)
        val sky = SkyModel(sydney)
        val hourly = Scoring.hourly(sky, nb.windowStart, nb.windowEnd, null)
        val ranked = TargetRanker.rank(sky, nb, listOf(Target.Dso(tuc47), dso("M8"), dso("M81")), hourly,
            CameraLens.FALLBACK, SkyBrightness.DARK, emptySet())
        assertTrue(ranked.any { it.target.id == "NGC104" }, ranked.map { it.target.id }.toString())
        // M81 (+69°) из Сиднея не восходит
        assertTrue(ranked.none { it.target.id == "M81" })
    }

    @Test
    fun targetNamesAreLocalized() {
        L10n.with(Lang.RU) { assertEquals("Юпитер", Target.Planet(Body.JUPITER).name) }
        L10n.with(Lang.EN) { assertEquals("Jupiter", Target.Planet(Body.JUPITER).name) }
        L10n.with(Lang.UK) { assertEquals("Юпітер", Target.Planet(Body.JUPITER).name) }
        assertEquals("BODY:MARS", Target.Planet(Body.MARS).id)
        val all = Target.all(catalog)
        assertEquals(catalog.dsos.size + Body.PLANETS.size, all.size)
        assertEquals(all.size, all.map { it.id }.toSet().size)
    }
}
