package starguide.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import kotlin.test.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.sky.SkySnapshot
import starguide.app.sky.SkyViewModel
import starguide.app.sky.enu
import starguide.app.sky.SkyTarget
import starguide.core.guide.GuidanceState
import starguide.core.guide.Orientation
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.sky.SkyModel
import java.time.Instant
import kotlin.system.measureTimeMillis

@OptIn(ExperimentalCoroutinesApi::class)
class SkyViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher); L10n.lang = Lang.RU }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun TestScope.vmLookingAtM42(azOffset: Double = 0.0, altOffset: Double = 0.0): Pair<SkyViewModel, TestContainer> {
        val c = TestContainer()
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = dispatcher, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        val sky = SkyModel(c.settings.settings.value.place!!.location)
        val aa = Spherical.altAz(SkyTarget.resolve(c.catalog, "M42")!!.enu(sky, c.clock.now()))
        assertTrue("M42 должна быть над горизонтом: ${aa.altDeg}", aa.altDeg > 20)
        vm.startSensors()
        // сглаживание: несколько одинаковых отсчётов, чтобы фильтр сошёлся
        repeat(40) {
            c.fakeOrientation.emit(Orientation.rotationLookingAt(aa.altDeg + altOffset, aa.azDeg + azOffset))
            advanceUntilIdle()
            Thread.sleep(2)
        }
        return vm to c
    }

    @Test
    fun onTargetWhenLookingAtIt() = runTest(dispatcher) {
        val (vm, _) = vmLookingAtM42()
        val g = assertNotNull(vm.live.value.guidance)
        assertEquals(GuidanceState.ON_TARGET, g.state)
        vm.stopSensors()
    }

    @Test
    fun turnRightWhenTargetIsToTheRight() = runTest(dispatcher) {
        val (vm, _) = vmLookingAtM42(azOffset = -20.0)
        val g = assertNotNull(vm.live.value.guidance)
        assertTrue(g.text, g.text.contains("вправо на 20"))
        vm.stopSensors()
    }

    /**
     * Планшет на Android 16 в альбомном положении (портрет на экранах ≥ 600 dp не держится): дисплей повёрнут на 90°.
     * Оси AR и масштаб превью должны считаться от поворота дисплея: цель по центру, крен 0, длинное поле по горизонтали.
     */
    @Test
    fun landscapeDisplayRotationIsUsedForAxesAndFocalLength() = runTest(dispatcher) {
        val c = TestContainer()
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = dispatcher, refreshMs = 0)
        vm.setViewport(2000f, 1080f)
        vm.setDisplayRotation(90)
        advanceUntilIdle()
        val sky = SkyModel(c.settings.settings.value.place!!.location)
        val aa = Spherical.altAz(SkyTarget.resolve(c.catalog, "M42")!!.enu(sky, c.clock.now()))
        vm.startSensors()
        repeat(40) {
            // телефон повёрнут в альбом (верх экрана — +X устройства) и смотрит на M42 без крена относительно экрана
            c.fakeOrientation.emit(Orientation.rotationLookingAt(aa.altDeg, aa.azDeg, 0.0, displayRotationDeg = 90))
            advanceUntilIdle()
            Thread.sleep(2)
        }
        val axes = assertNotNull(vm.live.value.axes)
        assertEquals("крен относительно экрана", 0.0, axes.rollDeg, 0.5)
        assertEquals(GuidanceState.ON_TARGET, assertNotNull(vm.live.value.guidance).state)
        val fov = vm.ui.value.previewFov
        val expected = starguide.core.guide.Projection.focalPxForView(fov.first, fov.second, 2000f, 1080f, landscapeDisplay = true)
        assertEquals(expected, assertNotNull(vm.live.value.cam).focalPx, 0.01f)
        vm.stopSensors()
    }

    @Test
    fun timeOffsetMakesItNotLive() = runTest(dispatcher) {
        val c = TestContainer()
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = dispatcher, refreshMs = 0)
        advanceUntilIdle()
        vm.setTimeOffsetMinutes(120)
        advanceUntilIdle()
        assertFalse(vm.ui.value.isLive)
        assertEquals(Instant.parse("2026-12-15T00:00:00Z"), vm.ui.value.time)
    }

    @Test
    fun calibrationRemovesCompassError() = runTest(dispatcher) {
        val c = TestContainer()
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = dispatcher, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        val sky = SkyModel(c.settings.settings.value.place!!.location)
        val sirius = Spherical.altAz(sky.fixed(101.2872, -16.7161, c.clock.now()).enu)
        assertTrue(sirius.altDeg > 5)
        vm.startSensors()
        // компас врёт на 9°: телефон смотрит на Сириус, а датчик говорит «на 9° левее»
        repeat(40) {
            c.fakeOrientation.emit(Orientation.rotationLookingAt(sirius.altDeg, sirius.azDeg - 9.0))
            advanceUntilIdle()
            Thread.sleep(2)
        }
        val cand = vm.calibrationCandidates().first { it.title == "Сириус" }
        assertTrue(vm.calibrateWith(cand))
        advanceUntilIdle()
        c.fakeOrientation.emit(Orientation.rotationLookingAt(sirius.altDeg, sirius.azDeg - 9.0))
        advanceUntilIdle()
        val fwd = Spherical.altAz(vm.live.value.axes!!.forward)
        assertEquals(sirius.azDeg, fwd.azDeg, 0.5)
        assertEquals(9, c.settings.settings.value.compassCorrection.size)
        vm.stopSensors()
    }

    /** Модель, у которой компас врёт на [errorDeg]: телефон смотрит на Сириус, датчик — на столько левее. */
    private fun TestScope.vmLookingAtSirius(errorDeg: Double): Triple<SkyViewModel, TestContainer, starguide.core.math.AltAz> {
        val c = TestContainer()
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = dispatcher, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        val sky = SkyModel(c.settings.settings.value.place!!.location)
        val sirius = Spherical.altAz(sky.fixed(101.2872, -16.7161, c.clock.now()).enu)
        vm.startSensors()
        point(c, sirius.altDeg, sirius.azDeg - errorDeg)
        return Triple(vm, c, sirius)
    }

    private fun TestScope.point(c: TestContainer, alt: Double, az: Double) {
        repeat(40) {
            c.fakeOrientation.emit(Orientation.rotationLookingAt(alt, az))
            advanceUntilIdle()
            Thread.sleep(2)
        }
    }

    @Test
    fun calibrationOffersOnlyObjectsNearCrosshair() = runTest(dispatcher) {
        val (vm, _, _) = vmLookingAtSirius(9.0)
        val near = vm.calibrationCandidates()
        assertTrue("Сириус в 9° должен предлагаться: $near", near.any { it.title == "Сириус" })
        assertTrue("дальше 15° от прицела не предлагаем: $near", near.all { it.offsetDeg <= SkyViewModel.CALIBRATION_RADIUS_DEG })
        assertEquals(near.sortedBy { it.offsetDeg }, near)
        // дальние яркие объекты есть на небе, но в списке калибровки их нет
        val far = vm.brightObjects().filter { it.offsetDeg > SkyViewModel.CALIBRATION_RADIUS_DEG }
        assertTrue(far.isNotEmpty())
        assertTrue(far.none { f -> near.any { it.id == f.id } })
        vm.stopSensors()
    }

    @Test
    fun calibrationRefusesCorrectionOver30Degrees() = runTest(dispatcher) {
        val (vm, c, _) = vmLookingAtSirius(9.0)
        // объект далеко от прицела (например, выбран по ошибке): поворот больше 30° не применяется
        val wrong = vm.brightObjects().first { it.offsetDeg > 45 && it.altDeg < 60 }
        val p = assertNotNull(vm.proposeCalibration(wrong))
        assertTrue("поправка ${p.deg}°", p.deg > SkyViewModel.MAX_CALIBRATION_DEG)
        assertTrue(p.tooLarge)
        assertFalse(vm.applyCalibration(p))
        assertFalse(vm.calibrateWith(wrong))
        advanceUntilIdle()
        assertTrue(c.settings.settings.value.compassCorrection.isEmpty())
        assertFalse(vm.ui.value.calibrated)
        // а близкая поправка показывает свой размер до применения
        val ok = assertNotNull(vm.proposeCalibration(vm.calibrationCandidates().first { it.title == "Сириус" }))
        assertEquals(9.0, ok.deg, 0.7)
        assertFalse(ok.tooLarge)
        vm.stopSensors()
    }

    @Test
    fun undoRestoresPreviousCorrection() = runTest(dispatcher) {
        val (vm, c, sirius) = vmLookingAtSirius(9.0)
        assertFalse(vm.ui.value.canUndoCalibration)
        assertTrue(vm.calibrateWith(vm.calibrationCandidates().first { it.title == "Сириус" }))
        advanceUntilIdle()
        val first = c.settings.settings.value.compassCorrection
        assertEquals(9, first.size)
        assertTrue(vm.ui.value.canUndoCalibration)
        // второй шаг: телефон «уехал» ещё на 5°
        point(c, sirius.altDeg, sirius.azDeg - 14.0)
        assertTrue(vm.calibrateWith(vm.calibrationCandidates().first { it.title == "Сириус" }))
        advanceUntilIdle()
        assertEquals(2, vm.ui.value.calibrationSteps)
        assertTrue(c.settings.settings.value.compassCorrection != first)
        vm.undoCalibration()
        advanceUntilIdle()
        assertEquals(first, c.settings.settings.value.compassCorrection)
        assertEquals(1, vm.ui.value.calibrationSteps)
        assertTrue(vm.ui.value.calibrated)
        vm.undoCalibration()
        advanceUntilIdle()
        assertTrue(c.settings.settings.value.compassCorrection.isEmpty())
        assertFalse(vm.ui.value.calibrated)
        assertFalse(vm.ui.value.canUndoCalibration)
        point(c, sirius.altDeg, sirius.azDeg - 9.0)
        assertEquals(Angles.wrap360(sirius.azDeg - 9.0), Spherical.altAz(vm.live.value.axes!!.forward).azDeg, 0.5)
        vm.stopSensors()
    }

    @Test
    fun snapshotIsFast() {
        val c = TestContainer()
        val sky = SkyModel(c.settings.settings.value.place!!.location)
        SkySnapshot.compute(c.catalog, sky, c.clock.now())
        val ms = measureTimeMillis { SkySnapshot.compute(c.catalog, sky, c.clock.now()) }
        assertTrue("снимок неба $ms мс", ms < 500)
    }
}
