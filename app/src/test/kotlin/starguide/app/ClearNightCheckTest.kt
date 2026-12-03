package starguide.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.test.assertNotNull
import starguide.app.plan.ClearNightCheck
import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.plan.CalendarNight
import starguide.core.plan.Night
import starguide.core.plan.ShootingCalendar
import starguide.core.plan.Target
import starguide.core.sky.GeoLocation
import starguide.core.weather.Forecast
import starguide.core.weather.WeatherHour
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class ClearNightCheckTest {
    private val kyiv = GeoLocation(50.45, 30.52, 179.0)
    private val zone = ZoneId.of("Europe/Kyiv")

    // 9 декабря 2026 — новолуние: ночи тёмные, оценка зависит только от облаков
    private val now = Instant.parse("2026-12-08T12:00:00Z")

    private fun forecast(cloud: (Instant) -> Int): Forecast {
        val start = now.minus(Duration.ofHours(24))
        val hours = (0 until 24 * 5).map { i ->
            val t = start.plus(Duration.ofHours(i.toLong()))
            val c = cloud(t)
            WeatherHour(t, c, c, 0, 0, 60, -8.0, 0.0, 5.0, 10.0, 20000.0, 0)
        }
        return Forecast(now, kyiv.latDeg, kyiv.lonDeg, zone.id, hours)
    }

    private fun nights(f: Forecast): List<CalendarNight> =
        ShootingCalendar.build(kyiv, zone, Night.eveningDateOf(now, zone), 3, f, Target.all().take(30), CameraLens.FALLBACK, SkyBrightness.SUBURB, emptySet(), topN = 2)

    @Test
    fun `clear night within 30 hours is announced once per night`() {
        val n = nights(forecast { 0 })
        val a = assertNotNull(ClearNightCheck.find(n, now, 60, 0L))
        assertTrue(a.night.hasForecast)
        assertTrue(a.window.start < now.plus(Duration.ofHours(30)))
        assertTrue(Duration.between(a.window.start, a.window.end) >= Duration.ofMinutes(90))
        assertTrue(a.window.maxScore >= 60)
        assertEquals(a.night.night.eveningDate, java.time.LocalDate.of(2026, 12, 8))

        // уже уведомили об этой ночи → следующая ночь (если начинается в ближайшие 30 ч) или ничего
        val next = ClearNightCheck.find(n, now, 60, a.window.start.toEpochMilli())
        if (next != null) assertTrue(Duration.between(a.window.start, next.window.start) >= Duration.ofHours(12))
    }

    @Test
    fun `cloudy nights and high threshold give nothing`() {
        assertNull(ClearNightCheck.find(nights(forecast { 100 }), now, 60, 0L))
        assertNull(ClearNightCheck.find(nights(forecast { 0 }), now, 101, 0L))
    }

    @Test
    fun `short clear gap is not enough`() {
        // ясно только час около местной полуночи
        val f = forecast { t -> if (t.atZone(zone).hour == 23) 0 else 100 }
        assertNull(ClearNightCheck.find(nights(f), now, 60, 0L))
    }

    @Test
    fun `nights without forecast are ignored`() {
        val n = ShootingCalendar.build(kyiv, zone, Night.eveningDateOf(now, zone), 3, null, Target.all().take(30), CameraLens.FALLBACK, SkyBrightness.SUBURB, emptySet(), topN = 2)
        assertNull(ClearNightCheck.find(n, now, 30, 0L))
    }
}
