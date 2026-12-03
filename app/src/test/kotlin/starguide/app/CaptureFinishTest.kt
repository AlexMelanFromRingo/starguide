package starguide.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import starguide.app.camera.CamState
import starguide.app.camera.CaptureSessionInfo
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CaptureViewModel
import starguide.app.camera.CapturedFrame
import starguide.app.camera.ManualCamera
import starguide.app.camera.SeriesState
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import starguide.app.data.JournalRepository
import starguide.core.journal.JournalEntry
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Конец серии при заполненной памяти: серия готова, журнал — предупреждение, session.json — completed. */
@OptIn(ExperimentalCoroutinesApi::class)
class CaptureFinishTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val main = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() = Dispatchers.resetMain()

    private val hw = CameraHardware(
        id = "0", physicalOf = null, openable = true, facingBack = true, hardwareLevel = "FULL",
        focalLengthsMm = listOf(6.3f), apertures = listOf(1.8f), sensorWidthMm = 9.8f, sensorHeightMm = 7.4f,
        pixelArray = null, pixelArrayMaxRes = null, jpegMax = android.util.Size(4000, 3000), yuvMax = null, rawMax = null,
        isoMin = 50, isoMax = 3200, maxAnalogIso = null, exposureMinNs = 100_000L, exposureMaxNs = 30_000_000_000L,
        maxFrameDurationNs = null, manualSensor = true, raw = true, manualPostProcessing = true, burst = true,
        logicalMulti = false, physicalIds = emptyList(), zoomRatioMin = null, zoomRatioMax = null,
        minFocusDistanceDiopters = null, hyperfocalDiopters = null, focusCalibration = null,
        noiseReductionOff = true, oisAvailable = false, cfa = null, whiteLevel = null,
    )

    private class FullJournal : JournalRepository {
        override val entries: StateFlow<List<JournalEntry>> = MutableStateFlow(emptyList())
        override suspend fun add(e: JournalEntry) = throw IOException("ENOSPC")
        override suspend fun update(e: JournalEntry) = throw IOException("ENOSPC")
        override suspend fun delete(id: String) = throw IOException("ENOSPC")
        override suspend fun exportTo(out: OutputStream) {}
        override suspend fun importFrom(input: InputStream): Result<Int> = Result.failure(IOException("ENOSPC"))
    }

    private inner class Container(private val base: TestContainer = TestContainer()) : AppContainer by base {
        override val journal: JournalRepository = FullJournal()
        override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
            override suspend fun read(): List<CameraHardware> = listOf(hw)
        }
        override fun newManualCamera(): ManualCamera = object : ManualCamera {
            override val state: StateFlow<CamState> = MutableStateFlow(CamState.Closed)
            override suspend fun open(hw: CameraHardware, preview: android.view.Surface?, previewSize: android.util.Size?, settings: CaptureSettings, mainEquivMm: Double?) {}
            override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {
                for (i in 0 until count) onFrame(CapturedFrame(startIndex + i, dark, 0L, 10_000_000_000L, 1600, jpegUri = "content://media/$i"))
            }
            override fun close() {}
        }
        override suspend fun onCaptureFinished(info: CaptureSessionInfo) = super<AppContainer>.onCaptureFinished(info)
    }

    @Test
    fun `journal failure after a normal series - Done with warning and completed session json`() = runTest(main) {
        val dir = tmp.newFolder("sessions")
        val vm = CaptureViewModel(Container(), "M31", dir)
        advanceUntilIdle()
        vm.update { it.copy(frames = 3, darkFrames = 0) }
        vm.start(null)
        advanceUntilIdle()
        val s = vm.ui.value.series
        assertTrue("$s", s is SeriesState.Done && s.journalFailed && !s.cancelled)
        val json = dir.listFiles()!!.single().resolve("session.json").readText()
        val info = Json { ignoreUnknownKeys = true }.decodeFromString(CaptureSessionInfo.serializer(), json)
        assertTrue("session.json: $json", info.completed && info.error == null && info.frames.size == 3)
    }
}
