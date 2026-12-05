package starguide.app.data

import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import starguide.app.R
import starguide.core.math.Angles
import starguide.core.sky.GeoLocation
import starguide.core.weather.Forecast
import starguide.core.weather.OpenMeteo
import starguide.core.weather.WeatherFormatException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/** Состояние прогноза погоды для экрана и фоновой проверки. */
sealed interface WeatherState {
    data object Idle : WeatherState
    data object Loading : WeatherState

    /** [stale] — прогноз из кэша старше срока свежести (идёт или не удалось обновление). */
    data class Ready(val forecast: Forecast, val stale: Boolean) : WeatherState

    /**
     * Прогноз получить не удалось. [message] — техническая подробность (для журнала/отладки), [messageRes] — причина
     * для пользователя на его языке, [cached] — последний прогноз для этого же места, если он есть.
     */
    data class Error(val message: String, val cached: Forecast?, @StringRes val messageRes: Int = R.string.plan_weather_err_generic) : WeatherState
}

/** Прогноз из последнего состояния: готовый или сохранённый при ошибке. */
val WeatherState.forecastOrCached: Forecast?
    get() = when (this) {
        is WeatherState.Ready -> forecast
        is WeatherState.Error -> cached
        else -> null
    }

/** Прогноз относится к месту [loc]: узел сетки Open-Meteo в пределах полуградуса от него. */
fun Forecast.matches(loc: GeoLocation): Boolean =
    abs(latDeg - loc.latDeg) < 0.5 && abs(Angles.wrap180(lonDeg - loc.lonDeg)) < 0.5

interface WeatherRepository {
    val state: StateFlow<WeatherState>

    /**
     * Обновить прогноз для [loc]. Без [force] свежий кэш (моложе 3 ч, то же место с точностью 0,01°) используется без сети.
     * Не бросает исключений: ошибка сети/формата — [WeatherState.Error].
     */
    suspend fun refresh(loc: GeoLocation, force: Boolean = false)
}

/**
 * Open-Meteo через HttpURLConnection (только HTTPS, таймауты 10 с, ответ до 5 МБ). Ответ кэшируется в [cacheFile]
 * как есть (с моментом загрузки и округлёнными координатами), так что прогноз переживает перезапуск и работу без сети.
 * [fetch] — загрузка тела ответа по URL (подменяется в тестах).
 */
class OpenMeteoWeatherRepository(
    private val cacheFile: File,
    private val clock: Clock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Общий предел на всю загрузку (соединение, ответ, тело): медленный сервер не держит «Загрузку» бесконечно. */
    private val deadlineMs: Long = FETCH_DEADLINE_MS,
    private val fetch: (String) -> String = { httpGet(it) },
) : WeatherRepository {
    private val _state = MutableStateFlow<WeatherState>(WeatherState.Idle)
    override val state: StateFlow<WeatherState> = _state.asStateFlow()

    private val mutex = Mutex()
    private var memory: Cached? = null
    private var diskRead = false

    private class Cached(val key: PlaceKey, val forecast: Forecast)

    /** Место с точностью 0,01° — как в запросе. */
    private data class PlaceKey(val lat: Long, val lon: Long) {
        companion object {
            fun of(loc: GeoLocation) = PlaceKey(Math.round(loc.latDeg * 100), Math.round(loc.lonDeg * 100))
        }
    }

    override suspend fun refresh(loc: GeoLocation, force: Boolean) = mutex.withLock {
        val key = PlaceKey.of(loc)
        if (!diskRead) {
            diskRead = true
            memory = withContext(io) { readCache() }
        }
        val now = clock.now()
        val cached = memory?.takeIf { it.key == key }?.forecast
        val fresh = cached != null && Duration.between(cached.fetchedAt, now).let { !it.isNegative && it < MAX_AGE }
        if (cached != null && fresh && !force) {
            _state.value = WeatherState.Ready(cached, stale = false)
            return@withLock
        }
        _state.value = if (cached != null) WeatherState.Ready(cached, stale = !fresh) else WeatherState.Loading

        val url = OpenMeteo.url(loc)
        _state.value = try {
            val body = withTimeoutOrNull(deadlineMs) { withContext(io) { runInterruptible { fetch(url) } } }
                ?: throw SocketTimeoutException("no forecast in $deadlineMs ms")
            val fetchedAt = clock.now()
            val forecast = OpenMeteo.parse(body, fetchedAt)
            memory = Cached(key, forecast)
            withContext(io) { writeCache(key, fetchedAt, body) }
            WeatherState.Ready(forecast, stale = false)
        } catch (e: WeatherFormatException) {
            WeatherState.Error(e.message ?: "format", cached, R.string.plan_weather_err_format)
        } catch (e: HttpStatusException) {
            WeatherState.Error("HTTP ${e.code}", cached, R.string.plan_weather_err_server)
        } catch (e: SocketTimeoutException) {
            WeatherState.Error(e.message ?: "timeout", cached, R.string.plan_weather_err_timeout)
        } catch (e: UnknownHostException) {
            WeatherState.Error(e.message ?: "no network", cached, R.string.plan_weather_err_offline)
        } catch (e: ConnectException) {
            WeatherState.Error(e.message ?: "no connection", cached, R.string.plan_weather_err_offline)
        } catch (e: NoRouteToHostException) {
            WeatherState.Error(e.message ?: "no route", cached, R.string.plan_weather_err_offline)
        } catch (e: TooLargeException) {
            WeatherState.Error(e.message ?: "too large", cached, R.string.plan_weather_err_format)
        } catch (e: IOException) {
            WeatherState.Error(e.message ?: e.javaClass.simpleName, cached, R.string.plan_weather_err_generic)
        } catch (e: SecurityException) {
            WeatherState.Error(e.message ?: "no permission", cached, R.string.plan_weather_err_generic)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // контракт «не бросает»: непредвиденный мусор в ответе — ошибка формата, а не падение экрана
            WeatherState.Error(e.message ?: e.javaClass.simpleName, cached, R.string.plan_weather_err_format)
        }
    }

    @Serializable
    private data class CacheFile(val version: Int = 1, val fetchedAtMs: Long, val lat: Long, val lon: Long, val raw: String)

    private fun readCache(): Cached? {
        if (!cacheFile.exists() || cacheFile.length() > MAX_BODY * 2) return null
        return try {
            val c = JSON.decodeFromString(CacheFile.serializer(), cacheFile.readText())
            if (c.version != 1) return null
            Cached(PlaceKey(c.lat, c.lon), OpenMeteo.parse(c.raw, Instant.ofEpochMilli(c.fetchedAtMs)))
        } catch (e: Exception) {
            // Повреждённый кэш не нужен: при следующей удачной загрузке он будет перезаписан.
            cacheFile.delete()
            null
        }
    }

    private fun writeCache(key: PlaceKey, fetchedAt: Instant, raw: String) {
        try {
            cacheFile.parentFile?.mkdirs()
            val tmp = File(cacheFile.parentFile, cacheFile.name + ".tmp")
            tmp.writeText(JSON.encodeToString(CacheFile.serializer(), CacheFile(fetchedAtMs = fetchedAt.toEpochMilli(), lat = key.lat, lon = key.lon, raw = raw)))
            if (!tmp.renameTo(cacheFile)) {
                cacheFile.delete()
                tmp.renameTo(cacheFile)
            }
        } catch (_: IOException) {
            // Кэш — не главное: прогноз уже в памяти.
        }
    }

    companion object {
        /** Прогноз старше этого срока обновляется. */
        val MAX_AGE: Duration = Duration.ofHours(3)
        const val MAX_BODY = 5 * 1024 * 1024
        private const val TIMEOUT_MS = 10_000

        /** Общий предел загрузки прогноза. */
        const val FETCH_DEADLINE_MS = 30_000L

        /** Обезличенный User-Agent (без сведений о телефоне и пользователе); версию подставляет контейнер. */
        @Volatile var userAgent: String = "StarGuide"

        /** Разрывает соединение, когда истёк общий предел (блокирующее чтение сокета иначе не прервать). */
        private val WATCHDOG = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "http-deadline").apply { isDaemon = true } }

        private val JSON = Json { ignoreUnknownKeys = true }

        /**
         * GET с таймаутами 10 с на соединение и каждое чтение и общим пределом [deadlineMs] (по его истечении соединение
         * разрывается → [SocketTimeoutException]); код ответа не 200 → [HttpStatusException], тело больше 5 МБ →
         * [TooLargeException]. Заголовок User-Agent — обезличенный [agent].
         */
        fun httpGet(url: String, agent: String = userAgent, deadlineMs: Long = FETCH_DEADLINE_MS): String {
            val conn = URL(url).openConnection() as HttpURLConnection
            val deadlineAt = System.nanoTime() + deadlineMs * 1_000_000
            val watchdog = WATCHDOG.schedule({ conn.disconnect() }, deadlineMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            try {
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("User-Agent", agent)
                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_OK) throw HttpStatusException(code)
                if (conn.contentLengthLong > MAX_BODY) throw TooLargeException()
                val input = conn.inputStream
                try {
                    return readLimited(input, MAX_BODY, deadlineAt)
                } finally {
                    // сначала разорвать соединение: закрытие потока иначе дочитывает остаток ответа
                    conn.disconnect()
                    runCatching { input.close() }
                }
            } catch (e: IOException) {
                if ((watchdog.isDone || System.nanoTime() > deadlineAt) && e !is HttpStatusException && e !is TooLargeException) {
                    throw SocketTimeoutException("no response in $deadlineMs ms").apply { initCause(e) }
                }
                throw e
            } finally {
                watchdog.cancel(false)
                conn.disconnect()
            }
        }

        /** Тело ответа до [limit] байт; [deadlineAt] (System.nanoTime) — к этому моменту чтение должно закончиться. */
        internal fun readLimited(input: InputStream, limit: Int, deadlineAt: Long = Long.MAX_VALUE): String {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) throw TooLargeException()
                out.write(buf, 0, n)
                // сервер, отдающий по байту чаще таймаута чтения, не держит загрузку дольше общего предела
                if (System.nanoTime() - deadlineAt > 0) throw SocketTimeoutException("response is too slow")
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}

/** Сервер ответил не 200. */
class HttpStatusException(val code: Int) : IOException("HTTP $code")

/** Ответ больше допустимого. */
class TooLargeException : IOException("response is too large")
