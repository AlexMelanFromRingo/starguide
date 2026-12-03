package starguide.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.camera.CamState
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CaptureViewModel
import starguide.app.camera.CapturedFrame
import starguide.app.camera.ImageSlot
import starguide.app.camera.ManualCamera
import starguide.app.camera.SeriesState
import starguide.app.camera.fallbackExecutor
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Камера, у которой открытие может кончаться ошибкой, а камера — «отключаться»; считает вызовы. */
private class ScriptedCamera : ManualCamera {
    private val _state = MutableStateFlow<CamState>(CamState.Closed)
    override val state: StateFlow<CamState> = _state
    var failOpens = 0
    var opens = 0
    var closes = 0
    var previewUpdates = 0
    var focusLocks = 0
    var captureError: Exception? = null
    var captureGate: CompletableDeferred<Unit>? = null
    val captured = ArrayList<CaptureSettings>()

    override suspend fun open(hw: CameraHardware, preview: android.view.Surface?, previewSize: android.util.Size?, settings: CaptureSettings, mainEquivMm: Double?) {
        opens++
        _state.value = if (failOpens-- > 0) CamState.Error("camera error 1 (in use)") else CamState.Ready(usingPhysical = false, zoomFallback = false)
    }

    fun disconnect() {
        _state.value = CamState.Error("camera disconnected")
    }

    override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {
        captured += settings
        captureGate?.await()
        captureError?.let { throw it }
        for (k in 0 until count) onFrame(CapturedFrame(startIndex + k, dark, 0L, (settings.exposureS * 1e9).toLong(), settings.iso))
    }

    override suspend fun focusLock(settings: CaptureSettings): Boolean {
        focusLocks++
        return true
    }

    override fun updatePreview(settings: CaptureSettings) {
        previewUpdates++
    }

    override fun close() {
        closes++
        if (_state.value !is CamState.Error) _state.value = CamState.Closed
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CameraLifecycleTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun container(cam: ManualCamera) = object : TestContainer() {
        override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
            override suspend fun read() = listOf(hw("0", 5.0f))
        }
        override fun newManualCamera(): ManualCamera = cam
    }

    private fun dir() = File(kotlin.io.path.createTempDirectory("sg").toFile(), "sessions")

    // ---------- повтор открытия (камеру ещё держал экран «Небо») ----------

    @Test
    fun failedOpenIsRetriedOnceAfter600ms() = runTest(dispatcher) {
        val cam = ScriptedCamera().apply { failOpens = 5 }
        val vm = CaptureViewModel(container(cam), null, dir(), nanoTime = { 1_000L })
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        runCurrent()
        assertEquals(1, cam.opens)
        advanceTimeBy(CaptureViewModel.RETRY_DELAY_MS - 1)
        runCurrent()
        assertEquals("до 600 мс повтора нет", 1, cam.opens)
        advanceTimeBy(2)
        runCurrent()
        assertEquals("через 600 мс — повтор", 2, cam.opens)
        advanceUntilIdle()
        assertEquals("повтор только один", 2, cam.opens)
    }

    @Test
    fun disconnectWithinTwoSecondsOfOpeningIsRetriedButNotLater() = runTest(dispatcher) {
        var now = 10_000_000_000L
        val cam = ScriptedCamera()
        val vm = CaptureViewModel(container(cam), null, dir(), nanoTime = { now })
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        advanceUntilIdle()
        assertEquals(1, cam.opens)
        now += 1_500_000_000L
        cam.disconnect()
        advanceUntilIdle()
        assertEquals("отключение через 1,5 с после открытия — повтор", 2, cam.opens)
        assertTrue(cam.state.value is CamState.Ready)

        val cam2 = ScriptedCamera()
        val vm2 = CaptureViewModel(container(cam2), null, dir(), nanoTime = { now })
        advanceUntilIdle()
        vm2.onSurface(surface())
        vm2.selectLens(lens("0", 5.0, 1.0))
        advanceUntilIdle()
        now += 2_500_000_000L
        cam2.disconnect()
        advanceUntilIdle()
        assertEquals("отключение через 2,5 с — без повтора, ошибка на экране", 1, cam2.opens)
    }

    // ---------- во время серии настройки не трогают камеру ----------

    @Test
    fun settingsChangesDuringASeriesDoNotTouchTheCamera() = runTest(dispatcher) {
        val cam = ScriptedCamera()
        val vm = CaptureViewModel(container(cam), null, dir())
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.update { it.copy(frames = 2, darkFrames = 0, delayS = 0, iso = 1600) }
        advanceUntilIdle()
        cam.captureGate = CompletableDeferred()
        vm.start(null)
        advanceUntilIdle()
        assertTrue(vm.ui.value.series is SeriesState.Running)
        val opens = cam.opens
        vm.update { it.copy(focusInfinity = false, focusDiopters = 0.5f) }
        vm.update { it.copy(iso = 400, raw = false) }
        vm.lockFocus()
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.recommend()
        advanceUntilIdle()
        assertEquals("updatePreview во время серии", 0, cam.previewUpdates)
        assertEquals("focusLock во время серии", 0, cam.focusLocks)
        assertEquals("открытие во время серии", opens, cam.opens)
        assertEquals(1600, vm.ui.value.settings?.iso)
        cam.captureGate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue("${vm.ui.value.series}", vm.ui.value.series is SeriesState.Done)
        // после серии настройки снова меняются
        vm.update { it.copy(iso = 400) }
        assertEquals(400, vm.ui.value.settings?.iso)
    }

    // ---------- поверхность превью ----------

    @Test
    fun surfaceLostDuringASeriesKeepsTheSeriesAndClosesTheCameraAfterwards() = runTest(dispatcher) {
        val cam = ScriptedCamera()
        val vm = CaptureViewModel(container(cam), null, dir())
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.update { it.copy(frames = 3, darkFrames = 0, delayS = 0) }
        advanceUntilIdle()
        cam.captureGate = CompletableDeferred()
        vm.start(null)
        advanceUntilIdle()
        val closes = cam.closes
        vm.onSurface(null)
        advanceUntilIdle()
        assertEquals("камера не закрыта посреди серии", closes, cam.closes)
        cam.captureGate!!.complete(Unit)
        advanceUntilIdle()
        val s = vm.ui.value.series
        assertTrue("$s", s is SeriesState.Done && s.info.frames.size == 3)
        assertTrue("после серии без поверхности камера закрыта", cam.closes > closes)
    }

    // ---------- сбой кадра ----------

    @Test
    fun aFailedFrameEndsTheSeriesWithAnErrorAndReopensTheCamera() = runTest(dispatcher) {
        val cam = ScriptedCamera()
        val vm = CaptureViewModel(container(cam), null, dir())
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.update { it.copy(frames = 3, darkFrames = 0, delayS = 0) }
        advanceUntilIdle()
        val opens = cam.opens
        cam.captureError = IllegalStateException("capture timed out")
        vm.start(null)
        advanceUntilIdle()
        val s = vm.ui.value.series
        assertTrue("$s", s is SeriesState.Failed && s.message == "capture timed out")
        assertEquals("после сбоя — новые сессия и ImageReader", opens + 1, cam.opens)
    }

    @Test
    fun timeoutCancellationFromTheCameraIsAFailureNotASilentHang() = runTest(dispatcher) {
        val cam = ScriptedCamera()
        val vm = CaptureViewModel(container(cam), null, dir())
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.update { it.copy(frames = 1, darkFrames = 0, delayS = 0) }
        advanceUntilIdle()
        // так выглядит withTimeout внутри камеры: CancellationException при живой корутине серии
        cam.captureError = kotlinx.coroutines.CancellationException("Timed out waiting for 15000 ms")
        vm.start(null)
        advanceUntilIdle()
        assertTrue("${vm.ui.value.series}", vm.ui.value.series is SeriesState.Failed)
    }
}

/** Ячейка образа кадра и исполнитель обратных вызовов камеры (ManualCamera.kt). */
class ImageSlotTest {
    private class Img : AutoCloseable {
        var closed = 0
        override fun close() { closed++ }
    }

    @Test
    fun firstImageIsKeptExtrasAreClosedAndCloseReleasesEverything() = kotlinx.coroutines.runBlocking {
        val slot = ImageSlot<Img>()
        val a = Img()
        val b = Img()
        slot.offer(a)
        slot.offer(b)
        assertEquals("лишний образ закрыт сразу", 1, b.closed)
        assertTrue(slot.await(100) === a)
        assertEquals(0, a.closed)
        slot.close()
        assertEquals("взятый образ закрыт в close()", 1, a.closed)
        val late = Img()
        slot.offer(late)
        assertEquals("опоздавший образ закрыт", 1, late.closed)
        assertNull(slot.await(10))
    }

    @Test
    fun awaitTimesOutWithoutAnImageAndCloseWakesTheWaiter() = kotlinx.coroutines.runBlocking {
        val slot = ImageSlot<Img>()
        assertNull(slot.await(20))
        slot.close()
        assertNull(slot.await(1_000))
    }

    @Test
    fun executorRunsCallbacksInlineWhenTheCameraThreadIsGone() {
        val ran = AtomicInteger()
        val posted = ArrayList<Runnable>()
        fallbackExecutor { posted += it; true }.execute { ran.incrementAndGet() }
        assertEquals("поток жив — задача отдана ему", 0, ran.get())
        assertEquals(1, posted.size)
        fallbackExecutor { false }.execute { ran.incrementAndGet() }
        assertEquals("поток остановлен — задача выполнена на месте (поздний onOpened закроет устройство)", 1, ran.get())
        assertFalse(posted.isEmpty())
    }
}
