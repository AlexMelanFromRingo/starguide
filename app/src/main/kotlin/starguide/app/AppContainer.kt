package starguide.app

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import starguide.app.data.AndroidLocationRepository
import starguide.app.data.Clock
import starguide.app.data.DataStoreSettingsRepository
import starguide.app.data.LocationRepository
import starguide.app.data.SettingsRepository
import starguide.core.catalog.Catalog

/** Зависимости приложения. В инструментальных тестах подменяется через [StarGuideApp.overrideContainer]. */
interface AppContainer {
    val appScope: CoroutineScope
    val clock: Clock
    val settings: SettingsRepository
    val location: LocationRepository
    val catalog: Catalog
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
}
