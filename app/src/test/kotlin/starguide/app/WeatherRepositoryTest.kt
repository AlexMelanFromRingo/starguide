package starguide.app

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import starguide.app.data.Clock
import starguide.app.data.HttpStatusException
import starguide.app.data.OpenMeteoWeatherRepository
import starguide.app.data.WeatherState
import starguide.core.sky.GeoLocation
import java.io.ByteArrayInputStream
import java.io.File
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant

class WeatherRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val kyiv = GeoLocation(50.4501, 30.5234, 179.0)
    private val lviv = GeoLocation(49.84, 24.03, 290.0)
    private val fixture: String by lazy { javaClass.classLoader!!.getResource("open_meteo_kyiv.json")!!.readText() }

    private var now: Instant = Instant.parse("2026-12-05T15:00:00Z")
    private val clock = Clock { now }
    private val urls = ArrayList<String>()
    private var failWith: Exception? = null

    private fun TestScope.repo(file: File = File(tmp.root, "forecast.json")) =
        OpenMeteoWeatherRepository(file, clock, StandardTestDispatcher(testScheduler)) { url ->
            urls += url
            failWith?.let { throw it }
            fixture
        }

    @Test
    fun `fresh cache for the same place is reused without network, also after restart`() = runTest {
        val a = repo()
        a.refresh(kyiv)
        assertTrue(a.state.value is WeatherState.Ready)
        assertEquals(1, urls.size)
        assertTrue("координаты округлены: ${urls[0]}", urls[0].contains("latitude=50.45&longitude=30.52"))

        now = now.plus(Duration.ofHours(2))
        a.refresh(kyiv)
        assertEquals(1, urls.size)

        // новый экземпляр читает кэш с диска
        val b = repo()
        b.refresh(GeoLocation(50.4512, 30.5199))
        assertEquals(1, urls.size)
        val ready = b.state.value as WeatherState.Ready
        assertFalse(ready.stale)
        assertEquals("Europe/Kyiv", ready.forecast.timezone)
    }

    @Test
    fun `old cache, another place or force trigger a request`() = runTest {
        val r = repo()
        r.refresh(kyiv)
        now = now.plus(Duration.ofHours(4))
        r.refresh(kyiv)
        assertEquals(2, urls.size)
        r.refresh(kyiv, force = true)
        assertEquals(3, urls.size)
        r.refresh(lviv)
        assertEquals(4, urls.size)
    }

    @Test
    fun `offline gives Error with the cached forecast for the same place only`() = runTest {
        val r = repo()
        r.refresh(kyiv)
        failWith = UnknownHostException("api.open-meteo.com")
        now = now.plus(Duration.ofHours(5))
        r.refresh(kyiv)
        val e = r.state.value as WeatherState.Error
        assertNotNull(e.cached)
        assertEquals(R.string.plan_weather_err_offline, e.messageRes)

        r.refresh(lviv)
        val e2 = r.state.value as WeatherState.Error
        assertEquals(null, e2.cached)
    }

    @Test
    fun `server error and garbage body are reported, damaged cache file is ignored`() = runTest {
        val file = File(tmp.root, "forecast.json")
        file.writeText("{not json")
        failWith = HttpStatusException(503)
        val r = repo(file)
        r.refresh(kyiv)
        val e = r.state.value as WeatherState.Error
        assertEquals(R.string.plan_weather_err_server, e.messageRes)
        assertEquals(null, e.cached)

        failWith = null
        val garbage = OpenMeteoWeatherRepository(File(tmp.root, "g.json"), clock, StandardTestDispatcher(testScheduler)) { "<html>maintenance</html>" }
        garbage.refresh(kyiv)
        assertEquals(R.string.plan_weather_err_format, (garbage.state.value as WeatherState.Error).messageRes)
    }

    @Test
    fun `body over the limit is rejected`() {
        val big = ByteArray(OpenMeteoWeatherRepository.MAX_BODY + 10) { 'a'.code.toByte() }
        val r = runCatching { OpenMeteoWeatherRepository.readLimited(ByteArrayInputStream(big), OpenMeteoWeatherRepository.MAX_BODY) }
        assertTrue(r.isFailure)
        assertEquals("ok", OpenMeteoWeatherRepository.readLimited(ByteArrayInputStream("ok".toByteArray()), 10))
    }
}
