package starguide.app

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import starguide.app.data.Clock
import starguide.app.data.OpenMeteoWeatherRepository
import starguide.app.data.WeatherState
import starguide.app.data.gpsPlaceName
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.sky.GeoLocation
import java.io.File
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.time.Instant

/** Open-Meteo: обезличенный User-Agent и общий предел загрузки; название места по GPS — на языке интерфейса. */
class NetworkAndPlaceTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private var server: HttpServer? = null

    @After fun tearDown() {
        server?.stop(0)
        L10n.lang = Lang.RU
    }

    private fun serve(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex -> runCatching { handler(ex) }; runCatching { ex.close() } }
        s.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}/v1/forecast"
    }

    @Test
    fun requestCarriesAGenericUserAgent() {
        var agent: String? = null
        val url = serve { ex ->
            agent = ex.requestHeaders.getFirst("User-Agent")
            val body = "{}".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.write(body)
        }
        assertEquals("{}", OpenMeteoWeatherRepository.httpGet(url, agent = "StarGuide/1.0.0"))
        assertEquals("StarGuide/1.0.0", agent)
    }

    /** Сервер присылает по байту чуть чаще таймаута чтения: без общего предела загрузка шла бы бесконечно. */
    @Test
    fun slowDripServerIsCutOffByTheOverallDeadline() {
        val url = serve { ex ->
            ex.sendResponseHeaders(200, 0)
            repeat(1000) {
                ex.responseBody.write(' '.code)
                ex.responseBody.flush()
                Thread.sleep(50)
            }
        }
        val t0 = System.nanoTime()
        val r = runCatching { OpenMeteoWeatherRepository.httpGet(url, deadlineMs = 400) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("${r.exceptionOrNull()}", r.exceptionOrNull() is SocketTimeoutException)
        assertTrue("оборвано через $ms мс", ms < 5_000)
    }

    @Test
    fun repositoryGivesUpAfterTheDeadlineWithATimeoutError() = runBlocking {
        val repo = OpenMeteoWeatherRepository(File(tmp.root, "f.json"), Clock { Instant.parse("2026-12-05T15:00:00Z") }, Dispatchers.IO, deadlineMs = 300) {
            Thread.sleep(20_000)
            "{}"
        }
        val t0 = System.nanoTime()
        repo.refresh(GeoLocation(50.45, 30.52, 0.0))
        val ms = (System.nanoTime() - t0) / 1_000_000
        val s = repo.state.value
        assertTrue("$s", s is WeatherState.Error && s.messageRes == R.string.plan_weather_err_timeout)
        assertTrue("$ms мс", ms < 5_000)
    }

    /** Ошибки геолокации — типизированные: экран сопоставляет причину со своей строкой, а не разбирает текст. */
    @Test
    fun locationErrorsAreTypedWithALocalizedFallbackMessage() {
        L10n.lang = Lang.EN
        val off = starguide.app.data.LocationFailure(starguide.app.data.LocationFailure.Reason.DISABLED)
        assertEquals(starguide.app.data.LocationFailure.Reason.DISABLED, off.reason)
        assertEquals("location is turned off in phone settings", off.message)
        L10n.lang = Lang.UK
        assertEquals("немає сигналу GPS", starguide.app.data.LocationFailure(starguide.app.data.LocationFailure.Reason.NO_SIGNAL).message)
        // без разрешения — по-прежнему SecurityException (диалог показывает просьбу о разрешении)
        assertTrue(starguide.app.data.LocationPermissionException() is SecurityException)
        assertEquals("немає дозволу на геолокацію", starguide.app.data.LocationPermissionException().message)
    }

    @Test
    fun gpsPlaceNameFollowsTheInterfaceLanguage() {
        L10n.lang = Lang.EN
        assertEquals("GPS ±12 m", gpsPlaceName(stale = false, accuracyM = 12))
        assertEquals("GPS (last known) ±40 m", gpsPlaceName(stale = true, accuracyM = 40))
        assertEquals("GPS", gpsPlaceName(stale = false, accuracyM = null))
        L10n.lang = Lang.UK
        assertEquals("GPS (останнє відоме) ±40 м", gpsPlaceName(stale = true, accuracyM = 40))
        L10n.lang = Lang.RU
        assertEquals("GPS (последнее известное)", gpsPlaceName(stale = true, accuracyM = null))
    }
}
