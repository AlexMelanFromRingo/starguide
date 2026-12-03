package starguide.app

import android.app.Application
import kotlinx.coroutines.launch
import starguide.core.catalog.Catalog

class StarGuideApp : Application() {
    val container: AppContainer by lazy { overrideContainer ?: DefaultAppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        syncCoreLanguage(this)
        // Каталог (5000 звёзд) грузим заранее в фоне, чтобы первый экран не ждал.
        container.appScope.launch { Catalog.default }
    }

    companion object {
        /** Для инструментальных тестов: задать до запуска Activity. */
        @Volatile
        var overrideContainer: AppContainer? = null
    }
}
