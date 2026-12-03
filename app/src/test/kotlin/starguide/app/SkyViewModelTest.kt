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

    @Test
    fun snapshotIsFast() {
        val c = TestContainer()
        val sky = SkyModel(c.settings.settings.value.place!!.location)
        SkySnapshot.compute(c.catalog, sky, c.clock.now())
        val ms = measureTimeMillis { SkySnapshot.compute(c.catalog, sky, c.clock.now()) }
        assertTrue("снимок неба $ms мс", ms < 500)
    }
}
