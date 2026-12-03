package starguide.app

import android.graphics.SurfaceTexture
import android.view.Surface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.camera.CamState
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CaptureViewModel
import starguide.app.camera.CapturedFrame
import starguide.app.camera.ManualCamera
import starguide.app.camera.SeriesState
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import starguide.core.optics.CameraLens
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Красная команда (платформа): жизненный цикл ручной камеры в модели экрана съёмки.
 *
 * [GatedCamera] ведёт себя как [starguide.app.camera.Camera2ManualCamera] в том, что важно здесь: `open()` сначала
 * закрывает прежнее устройство и потом ждёт `onOpened` (здесь — ворота [GatedCamera.release]); отменённый `open()`
 * камеру не открывает. `capture()` ждёт ворот [GatedCamera.captureGate] (длинная выдержка), затем отдаёт кадры.
 */
internal class GatedCamera : ManualCamera {
    class Open(val lensId: String, val surface: Surface?, val gate: CompletableDeferred<Unit> = CompletableDeferred())

    private val _state = MutableStateFlow<CamState>(CamState.Closed)
    override val state: StateFlow<CamState> = _state
    val opens = CopyOnWriteArrayList<Open>()
    private val inFlight = AtomicInteger()
    val maxInFlight = AtomicInteger()

    /** Что сейчас открыто (id объектива и поверхность превью); null — камера закрыта. */
    @Volatile var openLens: String? = null
    @Volatile var openSurface: Surface? = null

    @Volatile var captureGate: CompletableDeferred<Unit>? = null
    val captures = CopyOnWriteArrayList<Pair<CaptureSettings, Boolean>>()
    @Volatile var captureThread: String? = null
    @Volatile var onFrameThread: String? = null

    fun release(i: Int) = opens[i].gate.complete(Unit)

    override suspend fun open(hw: CameraHardware, preview: Surface?, previewSize: android.util.Size?, settings: CaptureSettings, mainEquivMm: Double?) {
        close()
        val o = Open(hw.id, preview)
        opens += o
        maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
        _state.value = CamState.Opening
        try {
            o.gate.await()
            openLens = hw.id
            openSurface = preview
            _state.value = CamState.Ready(usingPhysical = false, zoomFallback = false)
        } finally {
            inFlight.decrementAndGet()
        }
    }

    override suspend fun capture(
        settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean,
        isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit,
    ) {
        captureThread = Thread.currentThread().name
        captures += settings to dark
        captureGate?.await()
        for (k in 0 until count) {
            if (isCancelled()) return
            onFrameThread = Thread.currentThread().name
            onFrame(CapturedFrame(startIndex + k, dark, 0L, (settings.exposureS * 1e9).toLong(), settings.iso))
        }
    }

    override fun close() {
        openLens = null
        openSurface = null
        _state.value = CamState.Closed
    }
}

internal fun hw(id: String, focal: Float) = CameraHardware(
    id = id, physicalOf = null, openable = true, facingBack = true, hardwareLevel = "FULL",
    focalLengthsMm = listOf(focal), apertures = listOf(1.8f), sensorWidthMm = 6.4f, sensorHeightMm = 4.8f,
    pixelArray = null, pixelArrayMaxRes = null, jpegMax = null, yuvMax = null, rawMax = null,
    isoMin = 50, isoMax = 3200, maxAnalogIso = 800, exposureMinNs = 100_000L, exposureMaxNs = 30_000_000_000L, maxFrameDurationNs = 30_000_000_000L,
    manualSensor = true, raw = true, manualPostProcessing = true, burst = true, logicalMulti = false, physicalIds = emptyList(),
    zoomRatioMin = 1f, zoomRatioMax = 8f, minFocusDistanceDiopters = 10f, hyperfocalDiopters = null, focusCalibration = "CALIBRATED",
    noiseReductionOff = true, oisAvailable = false, cfa = 0, whiteLevel = 1023,
)

/** Объективы задаются напрямую: android.util.Size в JVM-тестах — заглушка, поэтому CameraLenses.lenses() пуст. */
internal fun lens(id: String, focal: Double, zoom: Double) =
    CameraLens(id, "${zoom}x", focal, 1.8, 6.4, 4.8, 4000, 3000, 50, 3200, 1e-4, 30.0, true, true, zoom)

internal fun surface(): Surface = Surface(SurfaceTexture(0))

@OptIn(ExperimentalCoroutinesApi::class)
class PlatformRedTeamTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun container(cam: GatedCamera) = object : TestContainer() {
        override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
            override suspend fun read() = listOf(hw("0", 5.0f), hw("2", 15.0f))
        }
        override fun newManualCamera(): ManualCamera = cam
    }

    /**
     * Пользователь нажимает «1x», а пока камера ещё открывается (openCamera — сотни мс), — «3x».
     * [CaptureViewModel.reopen] запускает второй `camera.open()` в viewModelScope, не отменяя первый: оба идут
     * одновременно. В [starguide.app.camera.Camera2ManualCamera] у них общие поля device/session/readers и общий
     * executor (он читает `handler` в момент вызова), так что «медленный» первый open, завершившись последним,
     * перезаписывает поля: открыт объектив 1x, а на экране выбран 3x (серия снимется не тем объективом), и одно
     * CameraDevice с его ImageReader утекает (его уже никто не закроет).
     */
    @Test
    fun rapidLensSwitchEndsWithTheLastSelectedLensOpen() = runTest(dispatcher) {
        val cam = GatedCamera()
        val vm = CaptureViewModel(container(cam), null, File(kotlin.io.path.createTempDirectory("sg").toFile(), "sessions"))
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        advanceUntilIdle()
        vm.selectLens(lens("2", 15.0, 3.0))
        advanceUntilIdle()
        assertEquals("2", vm.ui.value.lens?.id)
        // 3x открылся быстро, 1x — позже (onOpened пришёл вторым)
        cam.opens.filter { it.lensId == "2" }.forEach { it.gate.complete(Unit) }
        advanceUntilIdle()
        cam.opens.filter { it.lensId == "0" }.forEach { it.gate.complete(Unit) }
        advanceUntilIdle()
        assertEquals("на экране выбран 3x — открыт должен быть он", "2", cam.openLens)
        assertEquals("открытий одновременно (прежнее не отменено)", 1, cam.maxInFlight.get())
    }

    /**
     * Во время серии Activity пересоздаётся (тёмная тема по расписанию «от заката», режим сна Digital Wellbeing, смена
     * языка/шрифта, складной телефон; android:configChanges в манифесте нет). TextureView уничтожается →
     * onSurface(null) → camera.close(), новая поверхность приходит, но reopen() пропускается, пока серия Running.
     * После серии камеру уже никто не открывает: экран показывает Ready (finally в capture()), кнопка «Старт» активна,
     * а следующая серия падает «camera is not open» — до смены объектива или ухода с экрана.
     */
    @Test
    fun cameraIsReopenedOnTheNewSurfaceAfterASeriesDuringWhichTheActivityWasRecreated() = runTest(dispatcher) {
        val cam = GatedCamera()
        val vm = CaptureViewModel(container(cam), null, File(kotlin.io.path.createTempDirectory("sg").toFile(), "sessions"))
        advanceUntilIdle()
        val s1 = surface()
        vm.onSurface(s1)
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.update { it.copy(frames = 2, darkFrames = 0, delayS = 0) }
        advanceUntilIdle()
        cam.opens.forEach { it.gate.complete(Unit) }
        advanceUntilIdle()
        assertTrue(cam.openSurface === s1)

        cam.captureGate = CompletableDeferred()
        vm.start(null)
        advanceUntilIdle()
        // пересоздание Activity посреди серии
        vm.onSurface(null)
        val s2 = surface()
        vm.onSurface(s2)
        advanceUntilIdle()
        cam.captureGate!!.complete(Unit)
        advanceUntilIdle()
        cam.opens.forEach { it.gate.complete(Unit) }
        advanceUntilIdle()
        assertTrue("${vm.ui.value.series}", vm.ui.value.series is SeriesState.Done)
        assertTrue(
            "после серии камера должна снова работать на новой поверхности (открыт объектив: ${cam.openLens}, вызовов open: ${cam.opens.size})",
            cam.openSurface === s2,
        )
    }

    /**
     * Тёмные кадры должны сниматься с той же выдержкой и ISO, что и светлые (иначе мастер-дарк вычитается неверно).
     * [CaptureViewModel.captureDarks] берёт настройки из текущего состояния экрана, а не из сессии, и
     * [CaptureViewModel.update] принимает правки во время серии. Во время серии они доступны на деле: затемняющий
     * RunningOverlay (CaptureScreen.kt) — Box только с background, без pointerInput, поэтому касания проходят сквозь
     * него к чипам ISO/объектива и переключателю фокуса под ним (в темноте их не видно).
     */
    @Test
    fun darkFramesUseTheLightFrameSettingsOfTheSession() = runTest(dispatcher) {
        val cam = GatedCamera()
        val vm = CaptureViewModel(container(cam), null, File(kotlin.io.path.createTempDirectory("sg").toFile(), "sessions"))
        advanceUntilIdle()
        vm.onSurface(surface())
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.update { it.copy(frames = 2, darkFrames = 2, delayS = 0, iso = 1600, exposureS = 20.0) }
        advanceUntilIdle()
        cam.opens.forEach { it.gate.complete(Unit) }
        advanceUntilIdle()

        cam.captureGate = CompletableDeferred()
        vm.start(null)
        advanceUntilIdle()
        // касание «сквозь» затемнение попало на чип ISO 400
        vm.update { it.copy(iso = 400) }
        cam.captureGate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue("${vm.ui.value.series}", vm.ui.value.series is SeriesState.AwaitDarks)
        cam.captureGate = null
        vm.captureDarks()
        advanceUntilIdle()
        val lights = cam.captures.first { !it.second }.first
        val darks = cam.captures.first { it.second }.first
        assertEquals("ISO тёмных = ISO светлых", lights.iso, darks.iso)
        assertEquals("выдержка тёмных = выдержка светлых", lights.exposureS, darks.exposureS, 1e-9)
    }
}

/**
 * Серия идёт в viewModelScope (Dispatchers.Main) без смены диспетчера, а [starguide.app.camera.Camera2ManualCamera.capture]
 * на каждом кадре синхронно пишет DNG через DngCreator в MediaStore (12–50 Мп → 24–100 МБ), копию .raw16 того же размера
 * с `FileChannel.force()` и JPEG — всё в главном потоке; плюс session.json в onFrame. Секунды блокировки главного
 * потока на кадр: интерфейс замирает, нажатие «Отмена» во время записи может дать ANR.
 */
@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class CaptureThreadingRedTeamTest {
    private val main = newSingleThreadContext("test-main")

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    @Test
    fun seriesCaptureAndPerFrameFileIoDoNotRunOnTheMainThread() = runBlocking {
        val cam = GatedCamera()
        val c = object : TestContainer() {
            override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
                override suspend fun read() = listOf(hw("0", 5.0f))
            }
            override fun newManualCamera(): ManualCamera = cam
        }
        val vm = CaptureViewModel(c, null, File(kotlin.io.path.createTempDirectory("sg").toFile(), "sessions"))
        withTimeout(10_000) { vm.ui.first { !it.loading } }
        kotlinx.coroutines.withContext(main) {
            vm.onSurface(surface())
            vm.selectLens(lens("0", 5.0, 1.0))
            vm.update { it.copy(frames = 2, darkFrames = 0, delayS = 0) }
        }
        withTimeout(10_000) { while (cam.opens.isEmpty()) kotlinx.coroutines.delay(5) }
        cam.opens.forEach { it.gate.complete(Unit) }
        kotlinx.coroutines.withContext(main) { vm.start(null) }
        withTimeout(10_000) { vm.ui.first { it.series is SeriesState.Done || it.series is SeriesState.Failed } }
        assertNotNull(cam.captureThread)
        assertNotEquals("camera.capture() (DNG/RAW/JPEG I/O) в главном потоке", "test-main", cam.captureThread!!.substringBefore(" @"))
        assertNotEquals("onFrame (запись session.json) в главном потоке", "test-main", cam.onFrameThread!!.substringBefore(" @"))
    }
}
