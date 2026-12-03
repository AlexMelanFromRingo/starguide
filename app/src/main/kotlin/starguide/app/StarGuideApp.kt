package starguide.app

import android.app.Application
import kotlinx.coroutines.launch
import starguide.core.catalog.Catalog

class StarGuideApp : Application() {
    private val defaultContainer: AppContainer by lazy { DefaultAppContainer(this) }

    /**
     * Контейнер зависимостей. Подмена [overrideContainer] проверяется при каждом обращении: Application
     * создаётся раньше, чем тест успевает её задать, а Activity берёт контейнер в onCreate.
     */
    val container: AppContainer get() = overrideContainer ?: defaultContainer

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
