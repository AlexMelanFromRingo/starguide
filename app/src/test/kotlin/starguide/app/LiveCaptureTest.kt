package starguide.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import starguide.app.camera.CamState
import starguide.app.camera.CaptureMode
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CaptureViewModel
import starguide.app.camera.CapturedFrame
import starguide.app.camera.LiveMeta
import starguide.app.camera.ManualCamera
import starguide.app.camera.SeriesState
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import starguide.core.image.FloatImage
import java.io.File

/**
 * Живое сложение на реальных параметрах Galaxy S26 Ultra (предел выдержки 0,255 с): синтетические кадры неба с дрейфом
 * идут через модель экрана съёмки → LiveStacker → сохранение TIFF и JPEG → запись в журнал.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveCaptureTest {
    private val main = kotlinx.coroutines.newSingleThreadContext("test-main")

    @org.junit.Before fun setUp() = kotlinx.coroutines.Dispatchers.setMain(main)

    /** Хозяин моделей теста: очищается до снятия главного диспетчера, чтобы корутины моделей не пережили тест. */
    private val store = androidx.lifecycle.ViewModelStore()

    @org.junit.After fun tearDown() {
        // сначала дать модели закончить afterSeries() в «главном» потоке, затем отменить её scope
        runBlocking { kotlinx.coroutines.delay(200) }
        store.clear()
        kotlinx.coroutines.Dispatchers.resetMain()
        main.close()
    }

    private val s26main = CameraHardware(
        id = "5", physicalOf = "0", openable = false, facingBack = true, hardwareLevel = "LEVEL_3",
        focalLengthsMm = listOf(6.5f), apertures = listOf(1.4f), sensorWidthMm = 9.792f, sensorHeightMm = 7.344f,
        pixelArray = null, pixelArrayMaxRes = null, jpegMax = null, yuvMax = null, rawMax = null,
        isoMin = 9, isoMax = 3200, maxAnalogIso = 1200, exposureMinNs = 43_219L, exposureMaxNs = 255_098_784L, maxFrameDurationNs = 255_142_810L,
        manualSensor = true, raw = true, manualPostProcessing = true, burst = true, logicalMulti = false, physicalIds = emptyList(),
        zoomRatioMin = 1f, zoomRatioMax = 8f, minFocusDistanceDiopters = null, hyperfocalDiopters = null, focusCalibration = "APPROXIMATE",
        noiseReductionOff = true, oisAvailable = true, cfa = 2, whiteLevel = 1023,
    )

    /** «Камера», которая в живом режиме отдаёт [frames] кадров Ориона с дрейфом 0,3 пикс. за кадр, потом ждёт отмены. */
    private class SyntheticLiveCamera(private val frames: List<FloatImage>) : ManualCamera {
        override val state: StateFlow<CamState> = MutableStateFlow(CamState.Ready(true, false))
        var liveSettings: CaptureSettings? = null
        override suspend fun open(hw: CameraHardware, preview: android.view.Surface?, previewSize: android.util.Size?, settings: CaptureSettings, mainEquivMm: Double?) {}
        override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {}
        override suspend fun live(settings: CaptureSettings, isCancelled: () -> Boolean, onFrame: suspend (FloatImage, LiveMeta) -> Unit) {
            liveSettings = settings
            for ((i, f) in frames.withIndex()) {
                if (isCancelled()) return
                onFrame(f, LiveMeta((settings.exposureS * 1e9).toLong(), settings.iso, 0f, i.toLong(), 0))
            }
            while (!isCancelled()) kotlinx.coroutines.delay(10)
        }
        override fun close() {}
    }

    private fun frames(n: Int): List<FloatImage> = (0 until n).map { k ->
        val mono = TestSky.render(starguide.core.catalog.Catalog.default, 83.8 + k * 0.004, -5.4, 12.0, 60.0, 900, 680, noise = 0.03, seed = k + 1L)
        FloatImage(mono.width, mono.height, 3, FloatArray(mono.plane * 3) { mono.data[it % mono.plane] })
    }

    @Test
    fun liveStackingOnS26LimitsSavesResultAndJournal() = runBlocking {
        val cam = SyntheticLiveCamera(frames(14))
        val c = object : TestContainer() {
            override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
                override suspend fun read() = listOf(s26main)
            }
            override fun newManualCamera(): ManualCamera = cam
        }
        val factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = CaptureViewModel(c, "M42", c.sessionsDir) as T
        }
        val vm = androidx.lifecycle.ViewModelProvider(store, factory)[CaptureViewModel::class.java]
        withTimeout(10_000) { vm.ui.first { !it.loading } }
        // android.util.Size в JVM-тестах — заглушка, поэтому объектив S26 (физическая основная камера) задаём напрямую
        val lens = starguide.core.optics.CameraLens("5", "1x · 23 mm f/1.4", 6.5, 1.4, 9.792, 7.344, 4080, 3060, 9, 3200, 43_219e-9, 0.255098784, true, true, 1.0, "5")
        vm.selectLens(lens, recommend = true)
        withTimeout(10_000) { vm.ui.first { it.settings != null && it.plan != null } }
        val ui0 = vm.ui.value
        assertEquals("при пределе 0,255 с — режим живого сложения", CaptureMode.LIVE, ui0.settings!!.mode)
        assertEquals(3200, ui0.settings!!.iso)
        assertTrue(ui0.settings!!.exposureS <= 0.256)

        vm.startLive()
        withTimeout(60_000) { vm.ui.first { (it.series as? SeriesState.Live)?.live?.accepted ?: 0 >= 12 } }
        vm.stopLive(save = true)
        val done = withTimeout(30_000) { vm.ui.first { it.series is SeriesState.LiveDone || it.series is SeriesState.Failed } }.series
        assertTrue("$done", done is SeriesState.LiveDone)
        done as SeriesState.LiveDone
        assertTrue(done.frames >= 12)
        assertTrue(done.jpegUri != null && done.tiffUri != null)
        assertEquals(2, c.savedMedia.size)
        val entry = c.journal.entries.value.single()
        assertEquals("live", entry.source)
        assertEquals(listOf("M42"), entry.targetIds)
        assertTrue((entry.totalIntegrationS ?: 0.0) > 2.5)
    }
}
