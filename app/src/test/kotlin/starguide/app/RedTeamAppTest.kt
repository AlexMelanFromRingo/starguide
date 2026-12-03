package starguide.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.atlas.AtlasViewModel
import starguide.app.atlas.ObjectViewModel
import starguide.app.data.Clock
import starguide.app.data.Place
import starguide.app.data.PlaceSource
import starguide.app.data.Settings
import starguide.app.plan.PlanCalc
import starguide.app.sky.SkyViewModel
import starguide.core.catalog.Catalog
import starguide.core.guide.Orientation
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.math.Mat3
import starguide.core.math.Spherical
import starguide.core.optics.CameraLens
import starguide.core.plan.NightKind
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import java.time.Instant
import java.time.LocalDate
import kotlin.math.tan

/** Красная команда: падающие тесты на ошибки, которые проявляются в моделях экранов приложения. */
@OptIn(ExperimentalCoroutinesApi::class)
class RedTeamAppTest {
    private val dispatcher = StandardTestDispatcher()
    private val catalog = Catalog.default
    private val kyiv = Place(GeoLocation(50.4501, 30.5234, 179.0), "Kyiv", PlaceSource.MANUAL, "Europe/Kyiv")
    private var oldLang = L10n.lang

    @Before fun setUp() { Dispatchers.setMain(dispatcher); oldLang = L10n.lang; L10n.lang = Lang.RU }
    @After fun tearDown() { Dispatchers.resetMain(); L10n.lang = oldLang }

    private fun TestScope.look(c: TestContainer, altDeg: Double, azDeg: Double) {
        repeat(40) {
            c.fakeOrientation.emit(Orientation.rotationLookingAt(altDeg, azDeg))
            advanceUntilIdle()
            Thread.sleep(2)
        }
        // пересчёт не чаще раза в 33 мс: последний отсчёт — гарантированно после паузы
        Thread.sleep(40)
        c.fakeOrientation.emit(Orientation.rotationLookingAt(altDeg, azDeg))
        advanceUntilIdle()
    }

    /**
     * Компас исправен. 15.12.2026 00:00 по Киеву Капелла стоит почти в зените (≈ 85,5°) и первой попадает в список
     * калибровки, когда телефон поднят вверх. Пользователь навёл прицел на 0,5° мимо (меньше порога «в цели» 1°) и нажал
     * «Капелла». Азимутальная поправка по такой звезде равна 0,5°/cos 85,5° ≈ 6,4°, и после «калибровки» телефон,
     * точно направленный на Сириус, показывает азимут на ~6° мимо. Калибровка должна не ухудшать исправный компас.
     */
    @Test
    fun calibrationOnNearZenithStarWithSmallAimErrorDoesNotBreakHeading() = runTest(dispatcher) {
        val c = TestContainer()
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = dispatcher, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        vm.startSensors()
        look(c, 85.0, 0.0)
        val cand = vm.calibrationCandidates().maxByOrNull { it.altDeg }
        assertNotNull(cand)
        cand!!
        assertTrue("кандидат у зенита: ${cand.title} ${cand.altDeg}", cand.altDeg > 84.0)
        // прицел на 0,5° в сторону (по горизонтали), компас точный
        val o = cand.enu.normalized()
        val side = Spherical.enu(0.0, cand.azDeg + 90.0)
        val aimed = Spherical.altAz((o + side * tan(Math.toRadians(0.5))).normalized())
        look(c, aimed.altDeg, aimed.azDeg)
        assertTrue(vm.calibrateWith(cand))
        advanceUntilIdle()

        val sky = SkyModel(c.settings.settings.value.place!!.location)
        val sirius = Spherical.altAz(sky.fixed(101.2872, -16.7161, c.clock.now()).enu)
        look(c, sirius.altDeg, sirius.azDeg)
        val fwd = Spherical.altAz(vm.live.value.axes!!.forward)
        val err = starguide.core.math.Angles.wrap180(fwd.azDeg - sirius.azDeg)
        assertTrue("после калибровки по ${cand.title} азимут ошибается на ${"%.1f".format(err)}°", kotlin.math.abs(err) <= 1.5)
        vm.stopSensors()
    }

    /**
     * Без магнитометра (GAME_ROTATION_VECTOR) «север» датчика произволен и задаётся заново при каждой регистрации
     * датчика. Поправка, сохранённая в прошлом сеансе, к новому сеансу не относится, но модель сразу считает компас
     * откалиброванным (и экран прячет подсказку «нет компаса — откалибруйте по звезде»).
     */
    @Test
    fun gyroOnlyCalibrationFromPreviousSessionIsNotTreatedAsValid() = runTest(dispatcher) {
        val c = TestContainer(fakeOrientation = FakeOrientation(hasCompass = false))
        c.settings.update { it.copy(compassCorrection = Mat3.rotZ(40.0).toList()) }
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = dispatcher, refreshMs = 0)
        advanceUntilIdle()
        assertFalse("без компаса старая поправка не годится для нового сеанса гироскопа", vm.ui.value.calibrated)
    }

    private fun TestScope.objectVm(id: String, place: Place, now: Instant) = ObjectViewModel(
        id = id,
        catalog = catalog,
        settings = MutableStateFlow(Settings(loaded = true, place = place)),
        journal = MutableStateFlow(emptyList()),
        clock = Clock { now },
        lenses = { CameraLens.FALLBACK },
        compute = StandardTestDispatcher(testScheduler),
    )

    /**
     * 15.12.2026 10:00 по Киеву (восход ≈ 07:52): ночь 14→15 уже кончилась. «План» (PlanCalc.tonightDate) показывает
     * ночь 15 декабря, а карточка объекта — Night.eveningDateOf (до полудня — вчерашний вечер) — прошедшую ночь 14-го.
     */
    @Test
    fun objectCardAfterSunriseShowsTheComingNight() = runTest(dispatcher) {
        val now = Instant.parse("2026-12-15T08:00:00Z")
        val vm = objectVm("M42", kyiv, now)
        advanceUntilIdle()
        val expected = PlanCalc.tonightDate(kyiv.location, kyiv.zone(), now)
        assertEquals(LocalDate.parse("2026-12-15"), expected)
        val t = vm.ui.value.tonight
        assertNotNull(t)
        assertEquals("карточка объекта должна показывать ту же ночь, что и «План»", expected, t!!.night.eveningDate)
    }

    /** То же в атласе: окно «видно этой ночью» у M42 в 10:00 утра уже целиком в прошлом. */
    @Test
    fun atlasVisibilityAfterSunriseIsForTheComingNight() = runTest(dispatcher) {
        val now = Instant.parse("2026-12-15T08:00:00Z")
        val vm = AtlasViewModel(
            catalog = catalog,
            settings = MutableStateFlow(Settings(loaded = true, place = kyiv)),
            journal = MutableStateFlow(emptyList()),
            clock = Clock { now },
            lenses = { CameraLens.FALLBACK },
            compute = StandardTestDispatcher(testScheduler),
        )
        advanceUntilIdle()
        val m42 = vm.ui.value.rows.first { it.item.id == "M42" }
        val start = m42.vis?.windowStart
        assertNotNull(start)
        assertTrue("окно видимости M42 $start уже прошло (сейчас $now)", start!! > now)
    }

    /**
     * Хельсинки, 20.04.2026: по границам ночи есть 31 мин астрономической темноты (Солнце до −18,07° геометрически),
     * но кривая Солнца карточки объекта (SkyModel.sunAltDeg, с «рефракцией» ~0,55° на −18°) не опускается ниже −18°,
     * и график сумерек не рисует ни минуты темноты, противореча строке «Темнота …» из тех же границ.
     */
    @Test
    fun objectCardSunCurveAgreesWithNightBounds() = runTest(dispatcher) {
        val helsinki = Place(GeoLocation(60.17, 24.94, 20.0), "Helsinki", PlaceSource.MANUAL, "Europe/Helsinki")
        val vm = objectVm("M13", helsinki, Instant.parse("2026-04-20T17:00:00Z"))
        advanceUntilIdle()
        val t = vm.ui.value.tonight
        assertNotNull(t)
        t!!
        assertEquals(NightKind.NORMAL, t.night.kind)
        assertNotNull(t.night.astroDusk)
        val min = t.sunCurve.minOf { it.second }
        assertTrue("по границам ночи астрономическая темнота есть, а кривая Солнца не ниже $min°", min <= -18.0)
    }
}
