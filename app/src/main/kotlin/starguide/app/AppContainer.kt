package starguide.app

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import starguide.app.camera.Camera2ManualCamera
import starguide.app.camera.CaptureSessionInfo
import starguide.app.camera.ExposureProbe
import starguide.app.camera.ManualCamera
import starguide.app.camera.ExposureTester
import starguide.app.data.AndroidLocationRepository
import starguide.app.data.CameraHardwareReader
import starguide.app.data.CameraHardwareSource
import starguide.app.data.Clock
import starguide.app.data.DataStoreSettingsRepository
import starguide.app.data.FileJournalRepository
import starguide.app.data.JournalRepository
import starguide.app.data.LocationRepository
import starguide.app.data.OrientationSource
import starguide.app.data.SensorOrientationSource
import starguide.app.data.OpenMeteoWeatherRepository
import starguide.app.data.SettingsRepository
import starguide.app.data.WeatherRepository
import starguide.core.catalog.Catalog
import java.io.File

/** Зависимости приложения. В инструментальных тестах подменяется через [StarGuideApp.overrideContainer]. */
interface AppContainer {
    val appScope: CoroutineScope
    val clock: Clock
    val settings: SettingsRepository
    val location: LocationRepository
    val catalog: Catalog
    val cameraHardware: CameraHardwareSource
    val exposureTester: ExposureTester
    val orientation: OrientationSource

    /** Новый экземпляр движка ручной съёмки (на экран съёмки). */
    fun newManualCamera(): ManualCamera

    /** Папка сессий съёмки (копии RAW для сложения), вне резервной копии. */
    val sessionsDir: java.io.File

    /** Временные копии RAW в [sessionsDir]: размер, удаление, уборка. Один экземпляр на процесс (закрепления). */
    val sessions: starguide.app.data.SessionStore

    /** Постоянные права чтения на чужие снимки (сложение, журнал) и решение, можно ли передать право просмотрщику. */
    val uriGrants: starguide.app.data.UriGrants

    val journal: JournalRepository

    /** Сохранение результатов (сложение, подписанные снимки) в галерею. */
    val media: starguide.app.data.MediaSink

    /** По окончании серии — запись в журнал (id «cap-<сессия>», повторный вызов заменяет запись). */
    suspend fun onCaptureFinished(info: CaptureSessionInfo) {
        val lights = info.frames.filter { !it.dark }
        if (lights.isEmpty()) return
        val total = lights.sumOf { (it.exposureNs ?: (info.settings.exposureS * 1e9).toLong()) / 1e9 }
        journal.add(
            starguide.core.journal.JournalEntry(
                id = "cap-${info.id}",
                createdAt = clock.now().toEpochMilli(),
                observedAt = info.startedAtMs,
                title = info.targetId?.let { catalog.hit(it)?.title } ?: info.lensLabel,
                targetIds = listOfNotNull(info.targetId),
                lensLabel = info.lensLabel,
                focalMm = info.focalMm,
                exposureS = info.settings.exposureS,
                iso = lights.firstNotNullOfOrNull { it.iso } ?: info.settings.iso,
                frames = lights.size,
                totalIntegrationS = total,
                latRounded = info.latRounded,
                lonRounded = info.lonRounded,
                bortle = settings.settings.value.skyBortle,
                photoUris = lights.mapNotNull { it.jpegUri ?: it.dngUri }.take(30),
                source = "capture",
            ),
        )
    }

    /** Прогноз погоды (Open-Meteo) с кэшем в файле. */
    val weather: WeatherRepository

    /** Диспетчер файлового ввода-вывода (запись кадров, session.json). В JVM-тестах — упорядоченный тестовым планировщиком. */
    val io: CoroutineDispatcher get() = Dispatchers.IO

    /**
     * Идёт съёмка (серия, ожидание тёмных кадров, живое сложение): нижняя панель навигации скрыта, чтобы случайное
     * касание не увело с экрана. Выставляет экран съёмки.
     */
    val uiBusy: MutableStateFlow<Boolean>
}

class DefaultAppContainer(context: Context) : AppContainer {
    private val app = context.applicationContext
    override val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val clock: Clock = Clock.SYSTEM
    override val settings: SettingsRepository = DataStoreSettingsRepository(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { app.preferencesDataStoreFile("settings") },
        appScope,
    )
    override val location: LocationRepository = AndroidLocationRepository(app)
    override val catalog: Catalog by lazy { Catalog.default }
    override val cameraHardware: CameraHardwareSource = CameraHardwareReader(app)
    override val exposureTester: ExposureTester = ExposureProbe(app)
    override val orientation: OrientationSource = SensorOrientationSource(app)
    override fun newManualCamera(): ManualCamera = Camera2ManualCamera(app)
    override val sessionsDir: java.io.File get() = java.io.File(app.noBackupFilesDir, "sessions")
    override val sessions = starguide.app.data.SessionStore(java.io.File(app.noBackupFilesDir, "sessions"))
    override val media: starguide.app.data.MediaSink = starguide.app.data.GalleryMediaSink(app)
    override val uriGrants: starguide.app.data.UriGrants = starguide.app.data.AndroidUriGrants(app)
    override val journal: JournalRepository by lazy { FileJournalRepository(File(app.filesDir, "journal.json"), appScope, grants = uriGrants) }
    override val weather: WeatherRepository by lazy {
        // обезличенный User-Agent: только имя и версия приложения
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "1"
        OpenMeteoWeatherRepository.userAgent = "StarGuide/$version"
        OpenMeteoWeatherRepository(File(app.filesDir, "forecast.json"), clock)
    }
    override val uiBusy = MutableStateFlow(false)
}
