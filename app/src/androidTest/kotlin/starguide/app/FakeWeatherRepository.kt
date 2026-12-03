package starguide.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import starguide.app.data.WeatherRepository
import starguide.app.data.WeatherState
import starguide.core.sky.GeoLocation

/**
 * Погода без сети: состояние задаёт тест ([current]), [refresh] только считает вызовы
 * (или подставляет [onRefresh], если задан).
 */
class FakeWeatherRepository(
    initial: WeatherState = WeatherState.Idle,
    private val onRefresh: ((GeoLocation, Boolean) -> WeatherState)? = null,
) : WeatherRepository {
    val current = MutableStateFlow(initial)
    override val state: StateFlow<WeatherState> = current.asStateFlow()

    @Volatile
    var refreshCount = 0
        private set

    override suspend fun refresh(loc: GeoLocation, force: Boolean) {
        refreshCount++
        onRefresh?.let { current.value = it(loc, force) }
    }
}
