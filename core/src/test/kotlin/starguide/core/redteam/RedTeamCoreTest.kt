package starguide.core.redteam

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.geoVector
import starguide.core.guide.Calibration
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import starguide.core.plan.EventFinder
import starguide.core.plan.EventKind
import starguide.core.plan.MeteorShowers
import starguide.core.plan.Night
import starguide.core.plan.NightKind
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.sky.toAeTime
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Красная команда: падающие тесты на найденные ошибки астрономии/наведения.
 * Каждый тест опирается на независимую «истину» (Skyfield + DE421, официальный календарь IMO или физический расчёт).
 */
class RedTeamCoreTest {
    private val kyiv = GeoLocation(50.45, 30.52, 180.0)

    /**
     * Южные δ-Аквариды: рабочий список IMO 2026 (Meteor Shower Calendar 2026, таблица потоков) — максимум 31 июля,
     * λ⊙ = 128° (J2000). Skyfield/DE421: видимая долгота Солнца (эклиптика J2000) = 128° в 2026-07-31T13:35Z.
     * В коде λ⊙ = 125° → пик 28 июля ~10h UT, на 3 суток раньше.
     */
    @Test
    fun southernDeltaAquariidsPeakMatchesImoWorkingList() {
        val sda = MeteorShowers.ALL.single { it.id == "SDA" }
        val peak = MeteorShowers.peakTime(sda, 2026)
        val imo = Instant.parse("2026-07-31T13:35:00Z")
        val off = Duration.between(imo, peak).abs()
        assertTrue(off <= Duration.ofHours(12), "пик SDA $peak, по IMO (λ⊙=128°) $imo — расхождение ${off.toHours()} ч")
    }

    /**
     * Солнечное затмение 12.08.2026 в Киеве: максимум (84 %) — когда Солнце уже под горизонтом (−5,9°).
     * Skyfield/DE421 (топоцентрические Солнце и Луна, площадь перекрытия дисков) даёт: пока верхний край Солнца
     * над горизонтом (до ~17:23:30Z), закрыто не больше ~9 % диска. Событие же обещает «до 84 %» и важность 3.
     */
    @Test
    fun solarEclipseAtSunsetDoesNotPromiseCoverageThatHappensBelowHorizon() {
        val ev = L10n.with(Lang.EN) {
            EventFinder.find(kyiv, Instant.parse("2026-08-12T00:00:00Z"), Instant.parse("2026-08-13T00:00:00Z"))
        }
        val e = ev.single { it.kind == EventKind.SOLAR_ECLIPSE }
        val pct = Regex("Up to (\\d+)%").find(e.detail)?.groupValues?.get(1)?.toInt()
        assertNotNull(pct, e.detail)
        assertTrue(pct <= 15, "обещано закрытие $pct %, а над горизонтом видно не больше ~9 %: ${e.detail}")
        assertTrue(e.importance <= 2, "крошечный край затмения на закате не должен быть событием важности ${e.importance}")
    }

    /**
     * Калибровка по одной звезде у зенита. Компас исправен, пользователь навёл прицел с ошибкой 0,5° (меньше порога
     * «в цели» = 1°). Ошибка азимута наблюдения при высоте h — 0,5°/cos h, поэтому поворот «по азимуту»,
     * вычисленный из такой пары, раздувает 0,5° до 5,7° (h = 85°) и 14° (h = 88°) и сбивает весь горизонт.
     * Разумная поправка не должна сдвигать горизонт сильнее, чем в несколько раз превышает измеренное рассогласование.
     */
    @Test
    fun yawOnlyFromNearZenithStarDoesNotAmplifyAimError() {
        for (alt in listOf(85.0, 88.0)) {
            val observed = Spherical.enu(alt, 0.0)
            val predicted = (observed + Vec3.EAST * Math.toRadians(0.5)).normalized()
            val aimError = Angles.separationDeg(observed, predicted)
            val c = Calibration.yawOnly(observed, predicted)
            val horizon = Spherical.enu(0.0, 90.0)
            val shift = Angles.separationDeg(horizon, c * horizon)
            assertTrue(shift <= 2.0, "звезда на высоте $alt°: ошибка наведения ${"%.2f".format(aimError)}°, а поправка сдвигает горизонт на ${"%.1f".format(shift)}°")
        }
    }

    /**
     * Хельсинки, вечер 20.04.2026: Night.bounds (геометрический центр Солнца) даёт 31 мин астрономической темноты
     * (Солнце до −18,07°). SkyModel.sunAltDeg — им карточка объекта рисует сумерки — к Солнцу на −18° добавляет
     * «рефракцию» модели Refraction.Normal (~0,55°), и в середине той же темноты возвращает ≈ −17,5°.
     * Физически для светила на 18° под горизонтом рефракции нет (луча зрения нет вовсе).
     */
    @Test
    fun sunAltitudeAtAstronomicalDarknessIsBelowMinus18() {
        val helsinki = GeoLocation(60.17, 24.94)
        val nb = Night.bounds(helsinki, LocalDate.parse("2026-04-20"), ZoneId.of("Europe/Helsinki"))
        assertEquals(NightKind.NORMAL, nb.kind)
        val dusk = assertNotNull(nb.astroDusk)
        val dawn = assertNotNull(nb.astroDawn)
        val mid = dusk.plus(Duration.between(dusk, dawn).dividedBy(2))
        val alt = SkyModel(helsinki).sunAltDeg(mid)
        assertTrue(alt < -18.0, "посреди астрономической темноты ($mid) sunAltDeg = $alt°, а по границам ночи Солнце ниже −18°")
    }

    /**
     * Одно и то же направление (видимое Солнце) двумя путями: SkyModel.body (рефракция Astronomy Engine на всех высотах)
     * и SkyModel.fixed/SkyFrame (рефракция обнуляется ниже −1°). Ниже −1° они расходятся на ~0,6°: звёзды и планеты у
     * горизонта на одной и той же геометрической высоте рисуются на разной высоте.
     */
    @Test
    fun bodyAndFixedAgreeForTheSameDirectionBelowHorizon() {
        val sky = SkyModel(kyiv)
        val t = Instant.parse("2026-12-14T14:20:00Z") // Солнце на ≈ −4,25° геометрически
        val v = geoVector(Body.SUN.ae, t.toAeTime(), Aberration.Corrected)
        val (ra, dec) = Spherical.raDec(Vec3(v.x, v.y, v.z))
        val body = sky.body(Body.SUN, t).altDeg
        val fixed = sky.fixed(ra, dec, t).altDeg
        assertTrue(kotlin.math.abs(body - fixed) < 0.05, "одно направление: body=$body°, fixed=$fixed° (разница ${"%.2f".format(body - fixed)}°)")
    }
}
