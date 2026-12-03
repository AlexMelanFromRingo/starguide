package starguide.core.weather

import starguide.core.sky.GeoLocation
import starguide.core.testing.Fixtures
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenMeteoTest {
    private val fetched = Instant.parse("2026-12-03T14:47:00Z")

    @Test
    fun urlHasRoundedCoordinatesAndParameters() {
        val url = OpenMeteo.url(GeoLocation(50.4501, 30.5234))
        assertTrue(url.startsWith("https://api.open-meteo.com/v1/forecast?"), url)
        assertTrue("latitude=50.45&longitude=30.52" in url, url)
        assertTrue("forecast_days=16" in url)
        assertTrue("timeformat=unixtime" in url)
        assertTrue("timezone=auto" in url)
        for (f in OpenMeteo.HOURLY_FIELDS) assertTrue(f in url, f)
        val south = OpenMeteo.url(GeoLocation(-33.8688, 151.2093))
        assertTrue("latitude=-33.87&longitude=151.21" in south, south)
        assertTrue(',' !in south.substringBefore("&hourly"), "десятичная точка, не запятая")
    }

    @Test
    fun parsesRealKyivResponse() {
        val f = OpenMeteo.parse(Fixtures.text("open_meteo_kyiv.json"), fetched)
        assertTrue(f.hours.size >= 300, "часов: ${f.hours.size}")
        assertEquals("Europe/Kyiv", f.timezone)
        assertEquals(50.42, f.latDeg, 0.1)
        assertEquals(fetched, f.fetchedAt)
        assertTrue(f.hours.zipWithNext().all { (a, b) -> Duration.between(a.time, b.time) == Duration.ofHours(1) })
        for (h in f.hours) {
            assertTrue(h.cloudTotal in 0..100 && h.cloudLow in 0..100 && h.cloudMid in 0..100 && h.cloudHigh in 0..100)
            assertNotNull(h.humidity)
            assertNotNull(h.windKmh)
        }
        assertEquals(f.hours.last().time, f.horizon)
        // первый час — местная полночь 3 декабря
        assertEquals(Instant.parse("2026-12-02T22:00:00Z"), f.hours.first().time)
    }

    @Test
    fun atFindsNearestHourWithin40Minutes() {
        val f = OpenMeteo.parse(Fixtures.text("open_meteo_kyiv.json"), fetched)
        val h = f.hours[50]
        assertEquals(h.time, f.at(h.time)?.time)
        assertEquals(h.time, f.at(h.time.plus(Duration.ofMinutes(29)))?.time)
        assertEquals(h.time, f.at(h.time.minus(Duration.ofMinutes(25)))?.time)
        assertNull(f.at(f.hours.first().time.minus(Duration.ofMinutes(41))))
        assertNull(f.at(f.horizon.plus(Duration.ofMinutes(45))))
        assertNotNull(f.at(f.horizon.plus(Duration.ofMinutes(35))))
    }

    @Test
    fun toleratesNullsAndMissingArrays() {
        val json = """
            {"latitude":50.4,"longitude":30.5,"timezone":"Europe/Kyiv","utc_offset_seconds":7200,
             "hourly":{"time":[1796248800,1796252400,1796256000,1796259600,null],
               "cloud_cover":[10,null,null,50,20],
               "cloud_cover_low":[5,null,40,null,1],
               "cloud_cover_mid":[null,null,10,null,2],
               "relative_humidity_2m":[95,null,80,70,60],
               "wind_speed_10m":[3.5,null,null,null]}}
        """.trimIndent()
        val f = OpenMeteo.parse(json, fetched)
        // час 2 — без облачности вовсе — пропущен; час 5 — без времени — пропущен
        assertEquals(3, f.hours.size)
        val (a, b, c) = f.hours
        assertEquals(10, a.cloudTotal); assertEquals(5, a.cloudLow); assertEquals(0, a.cloudMid); assertEquals(0, a.cloudHigh)
        assertEquals(95, a.humidity); assertEquals(3.5, a.windKmh)
        assertNull(a.gustKmh); assertNull(a.visibilityM); assertNull(a.precipProb); assertNull(a.dewPointC)
        // общая облачность восстановлена по слоям: 1 − 0,6·0,9 = 46 %
        assertEquals(46, b.cloudTotal); assertEquals(40, b.cloudLow)
        assertNull(b.windKmh)
        // слоёв нет — вся облачность считается низкой
        assertEquals(50, c.cloudTotal); assertEquals(50, c.cloudLow)
    }

    @Test
    fun isoTimesAreAccepted() {
        val json = """{"latitude":1,"longitude":2,"utc_offset_seconds":7200,"hourly":{"time":["2026-12-03T00:00"],"cloud_cover":[0]}}"""
        val f = OpenMeteo.parse(json, fetched)
        assertEquals(Instant.parse("2026-12-02T22:00:00Z"), f.hours.single().time)
        assertNull(f.timezone)
    }

    @Test
    fun brokenJsonThrowsWeatherFormatException() {
        assertFailsWith<WeatherFormatException> { OpenMeteo.parse("{\"latitude\": 50.4, \"hourly\": [", fetched) }
        assertFailsWith<WeatherFormatException> { OpenMeteo.parse("[]", fetched) }
        assertFailsWith<WeatherFormatException> { OpenMeteo.parse("", fetched) }
        assertFailsWith<WeatherFormatException> { OpenMeteo.parse("""{"error":true,"reason":"Latitude must be in range"}""", fetched) }
        assertFailsWith<WeatherFormatException> { OpenMeteo.parse("""{"latitude":1,"longitude":2}""", fetched) }
        assertFailsWith<WeatherFormatException> { OpenMeteo.parse("""{"latitude":1,"longitude":2,"hourly":{"time":[1]}}""", fetched) }
        val truncated = Fixtures.text("open_meteo_kyiv.json").let { it.substring(0, it.length / 2) }
        assertFailsWith<WeatherFormatException> { OpenMeteo.parse(truncated, fetched) }
    }
}
