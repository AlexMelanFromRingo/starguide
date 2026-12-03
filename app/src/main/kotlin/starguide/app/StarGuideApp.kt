package starguide.app

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import starguide.app.plan.ClearNightWorker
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
        // Временные копии RAW старше 14 дней, уже сохранённые в галерее или сложенные, — удалить.
        container.appScope.launch(Dispatchers.IO) { runCatching { container.sessions.autoClean(System.currentTimeMillis()) } }
        // Уведомления о ясных ночах: периодическая проверка включается и выключается вместе с настройкой.
        val c = container
        c.appScope.launch {
            c.settings.settings.filter { it.loaded }.map { it.notifyEnabled }.distinctUntilChanged().collect { on ->
                runCatching { if (on) ClearNightWorker.schedule(this@StarGuideApp) else ClearNightWorker.cancel(this@StarGuideApp) }
            }
        }
    }

    companion object {
        /** Для инструментальных тестов: задать до запуска Activity. */
        @Volatile
        var overrideContainer: AppContainer? = null
    }
}
