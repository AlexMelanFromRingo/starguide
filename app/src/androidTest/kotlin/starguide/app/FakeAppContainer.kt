package starguide.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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
import starguide.core.catalog.Catalog
import starguide.core.sky.GeoLocation
import java.io.File
import java.time.Instant

/**
 * Контейнер для инструментальных тестов: всё в памяти, без диска, сети, GPS и камеры.
 * Место фиксировано ([KYIV]), время — [NOW]. Нужную подмену передайте в конструктор:
 * `FakeAppContainer(journal = FakeJournalRepository(listOf(entry)))`.
 *
 * Подключение — до запуска Activity (Application к этому моменту уже создан, контейнер берётся в onCreate):
 * ```
 * StarGuideApp.overrideContainer = FakeAppContainer()
 * ActivityScenario.launch(MainActivity::class.java)
 * ```
 * Новую зависимость [AppContainer] добавляйте сюда параметром со значением по умолчанию, а сам фейк — отдельным файлом.
 */
class FakeAppContainer(
    override val settings: FakeSettingsRepository = FakeSettingsRepository(),
    override val journal: FakeJournalRepository = FakeJournalRepository(),
    override val clock: Clock = Clock { NOW },
    override val location: LocationRepository = FailingLocationRepository,
    override val cameraHardware: CameraHardwareSource = NoCameraHardware,
    override val exposureTester: ExposureTester = FailingExposureTester,
    override val catalog: Catalog = Catalog.default,
    override val orientation: OrientationSource = NoOrientationSource,
    override val weather: WeatherRepository = FakeWeatherRepository(),
) : AppContainer {
    override val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override fun newManualCamera(): ManualCamera = NoManualCamera()
    override val sessionsDir: File = File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp", "sessions-test")

    companion object {
        val NOW: Instant = Instant.parse("2026-12-03T19:30:00Z")
        val KYIV = Place(GeoLocation(50.4501, 30.5234, 179.0), "Kyiv", PlaceSource.MANUAL, "Europe/Kyiv")
    }
}

/** Настройки в памяти; по умолчанию — загружены, место [FakeAppContainer.KYIV]. */
class FakeSettingsRepository(initial: Settings = Settings(loaded = true, place = FakeAppContainer.KYIV)) : SettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: StateFlow<Settings> = state.asStateFlow()

    override suspend fun update(transform: (Settings) -> Settings) {
        state.update(transform)
    }
}

/** Геолокация недоступна (как без разрешения). */
object FailingLocationRepository : LocationRepository {
    override suspend fun locate(timeoutMs: Long): Result<Place> = Result.failure(SecurityException("no location in tests"))
    override fun hasPermission(): Boolean = false
}

/** Камер нет. */
object NoCameraHardware : CameraHardwareSource {
    override suspend fun read(): List<CameraHardware> = emptyList()
}

/** Проверка выдержки всегда неудачна. */
object FailingExposureTester : ExposureTester {
    override suspend fun run(target: CameraHardware, exposureNs: Long, iso: Int): ProbeResult =
        ProbeResult(ok = false, requestedNs = exposureNs, actualNs = null, iso = null, elapsedMs = 0, message = "no camera in tests")
}

/** Датчиков ориентации нет. */
object NoOrientationSource : OrientationSource {
    override val available: Boolean = false
    override val hasCompass: Boolean = false
    override fun samples(): Flow<OrientationSample> = emptyFlow()
}

/** Камера не открывается. */
class NoManualCamera : ManualCamera {
    private val _state = MutableStateFlow<CamState>(CamState.Closed)
    override val state: StateFlow<CamState> = _state.asStateFlow()
    override suspend fun open(hw: CameraHardware, preview: Surface?, previewSize: Size?, settings: CaptureSettings, mainEquivMm: Double?) {
        _state.value = CamState.Error("no camera in tests")
    }
    override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {}
    override fun close() {}
}
