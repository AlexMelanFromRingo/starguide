package starguide.app

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    /** Вызывается по окончании серии (запись в журнал). */
    suspend fun onCaptureFinished(info: CaptureSessionInfo) {}

    val journal: JournalRepository

    /** Прогноз погоды (Open-Meteo) с кэшем в файле. */
    val weather: WeatherRepository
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
    override val journal: JournalRepository by lazy { FileJournalRepository(File(app.filesDir, "journal.json"), appScope) }
    override val weather: WeatherRepository by lazy { OpenMeteoWeatherRepository(File(app.filesDir, "forecast.json"), clock) }
}
