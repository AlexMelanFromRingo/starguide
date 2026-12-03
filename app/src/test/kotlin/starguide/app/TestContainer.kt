package starguide.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import starguide.app.camera.CamState
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CapturedFrame
import starguide.app.camera.ExposureTester
import starguide.app.camera.ManualCamera
import starguide.app.camera.ProbeResult
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import starguide.app.data.Clock
import starguide.app.data.LocationRepository
import starguide.app.data.OrientationSample
import starguide.app.data.OrientationSource
import starguide.app.data.Place
import starguide.app.data.PlaceSource
import starguide.app.data.Settings
import starguide.app.data.SettingsRepository
import starguide.app.data.WeatherRepository
import starguide.app.data.WeatherState
import starguide.core.catalog.Catalog
import starguide.core.sky.GeoLocation
import java.io.File
import java.time.Instant

class FakeSettings(initial: Settings) : SettingsRepository {
    private val flow = MutableStateFlow(initial)
    override val settings: StateFlow<Settings> = flow
    override suspend fun update(transform: (Settings) -> Settings) = flow.update(transform)
}

class FakeOrientation(override val available: Boolean = true, override val hasCompass: Boolean = true) : OrientationSource {
    val flow = MutableSharedFlow<OrientationSample>(replay = 1, extraBufferCapacity = 16)
    override fun samples(): Flow<OrientationSample> = flow
    fun emit(r: FloatArray) = flow.tryEmit(OrientationSample(r, 3, null, System.nanoTime()))
}

/** Контейнер для JVM-тестов моделей экранов. */
open class TestContainer(
    now: Instant = Instant.parse("2026-12-14T22:00:00Z"),
    place: Place? = Place(GeoLocation(50.45, 30.52, 180.0), "Kyiv", PlaceSource.MANUAL, "Europe/Kyiv"),
    val fakeOrientation: FakeOrientation = FakeOrientation(),
    tmp: File = kotlin.io.path.createTempDirectory("sg").toFile(),
) : AppContainer {
    override val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    override val clock: Clock = Clock { now }
    override val settings = FakeSettings(Settings(loaded = true, place = place))
    override val location: LocationRepository = object : LocationRepository {
        override suspend fun locate(timeoutMs: Long): Result<Place> = Result.failure(IllegalStateException("no gps"))
        override fun hasPermission() = false
    }
    override val catalog: Catalog = Catalog.default
    override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
        override suspend fun read(): List<CameraHardware> = emptyList()
    }
    override val exposureTester: ExposureTester = object : ExposureTester {
        override suspend fun run(target: CameraHardware, exposureNs: Long, iso: Int) = ProbeResult(false, exposureNs, null, null, 0, "fake")
    }
    override val orientation: OrientationSource = fakeOrientation
    override fun newManualCamera(): ManualCamera = object : ManualCamera {
        override val state: StateFlow<CamState> = MutableStateFlow(CamState.Closed)
        override suspend fun open(hw: CameraHardware, preview: android.view.Surface?, previewSize: android.util.Size?, settings: CaptureSettings, mainEquivMm: Double?) {}
        override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {}
        override fun close() {}
    }
    override val sessionsDir: File = File(tmp, "sessions")
    override val sessions = starguide.app.data.SessionStore(sessionsDir)
    override val uriGrants: starguide.app.data.UriGrants = starguide.app.data.UriGrants.NONE
    override val journal = InMemoryJournal()
    val savedMedia = java.util.concurrent.CopyOnWriteArrayList<String>()
    override val media: starguide.app.data.MediaSink = object : starguide.app.data.MediaSink {
        override suspend fun saveTiff(folder: String, name: String, linear: starguide.core.image.FloatImage) = "content://test/$folder/$name.tif".also { savedMedia += it }
        override suspend fun saveStretchedJpeg(folder: String, name: String, linear: starguide.core.image.FloatImage) = "content://test/$folder/$name.jpg".also { savedMedia += it }
    }
    override val weather = FakeWeather()
    override val io: kotlinx.coroutines.CoroutineDispatcher = TestIo
    override val uiBusy = MutableStateFlow(false)
}

/**
 * «Ввод-вывод» для JVM-тестов: задачи встают в очередь главного диспетчера теста (под runTest — детерминированно,
 * advanceUntilIdle их выполняет), а исполняются в отдельном потоке «test-io», пока главный ждёт. Так проверяется,
 * что работа ушла с главного потока, и тесты остаются упорядоченными.
 */
object TestIo : kotlinx.coroutines.CoroutineDispatcher() {
    private val thread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "test-io").apply { isDaemon = true } }

    override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
        Dispatchers.Main.dispatch(context, Runnable { thread.submit(block).get() })
    }
}

/** Погода без сети: [onRefresh] задаёт новое состояние, [refreshes] — число вызовов. */
class FakeWeather(initial: WeatherState = WeatherState.Idle) : WeatherRepository {
    val current = MutableStateFlow(initial)
    override val state: StateFlow<WeatherState> = current
    var onRefresh: ((GeoLocation) -> WeatherState)? = null
    var refreshes = 0

    override suspend fun refresh(loc: GeoLocation, force: Boolean) {
        refreshes++
        onRefresh?.let { current.value = it(loc) }
    }
}

class InMemoryJournal : starguide.app.data.JournalRepository {
    private val flow = MutableStateFlow<List<starguide.core.journal.JournalEntry>>(emptyList())
    override val entries: StateFlow<List<starguide.core.journal.JournalEntry>> = flow
    override suspend fun add(e: starguide.core.journal.JournalEntry) = flow.update { l -> (l.filter { it.id != e.id } + e).sortedByDescending { it.observedAt } }
    override suspend fun update(e: starguide.core.journal.JournalEntry) = add(e)
    override suspend fun delete(id: String) = flow.update { l -> l.filter { it.id != id } }
    override suspend fun exportTo(out: java.io.OutputStream) {}
    override suspend fun importFrom(input: java.io.InputStream): Result<Int> = Result.failure(UnsupportedOperationException())
}
