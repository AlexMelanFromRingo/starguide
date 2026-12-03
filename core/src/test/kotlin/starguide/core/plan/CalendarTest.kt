package starguide.core.plan

import starguide.core.catalog.Catalog
import starguide.core.catalog.DeepSkyObject
import starguide.core.catalog.DsoType
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.sky.GeoLocation
import starguide.core.testing.Fixtures
import starguide.core.weather.OpenMeteo
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CalendarTest {
    private val zone = ZoneId.of("Europe/Kyiv")
    private val kyiv = GeoLocation(50.45, 30.52, 180.0)
    private val start = LocalDate.of(2026, 12, 3)
    private val targets = Target.all(Catalog.default)
    private val lenses = CameraLens.FALLBACK

    private fun build(
        loc: GeoLocation = kyiv, z: ZoneId = zone, from: LocalDate = start, days: Int = 42,
        forecast: starguide.core.weather.Forecast? = null, t: List<Target> = targets,
    ) = ShootingCalendar.build(loc, z, from, days, forecast, t, lenses, SkyBrightness.SUBURB, emptySet())

    @Test
    fun fortyTwoNightsWithoutForecast() {
        val cal = L10n.with(Lang.RU) { build() }
        assertEquals(42, cal.size)
        assertEquals((0L until 42L).map { start.plusDays(it) }, cal.map { it.night.eveningDate })
        for (n in cal) {
            assertFalse(n.hasForecast)
            assertTrue(n.score in 0..100)
            assertTrue(n.topTargets.size <= 3)
            assertTrue(n.moonlessDarkHours in 0.0..24.0)
            assertTrue(n.hourly.zipWithNext().all { (a, b) -> a.time < b.time })
            assertEquals((100.0 * min(1.0, n.moonlessDarkHours / 6.0)).roundToInt(), n.score)
            for (e in n.events) assertEquals(n.night.eveningDate, Night.eveningDateOf(e.time, zone), e.toString())
            assertTrue(n.events.zipWithNext().all { (a, b) -> a.time <= b.time })
        }
        // около новолуния (9 дек) тёмных безлунных часов больше, чем около полнолуния (24 дек)
        val newMoon = cal.first { it.night.eveningDate == LocalDate.of(2026, 12, 8) }
        val fullMoon = cal.first { it.night.eveningDate == LocalDate.of(2026, 12, 23) }
        assertTrue(newMoon.moonlessDarkHours > fullMoon.moonlessDarkHours + 5.0, "${newMoon.moonlessDarkHours} vs ${fullMoon.moonlessDarkHours}")
        assertTrue(newMoon.score > fullMoon.score)
        assertEquals("Полнолуние", fullMoon.moon.phaseName)
        // Геминиды — в ночь 13 или 14 декабря
        val gem = cal.filter { n -> n.events.any { it.kind == EventKind.METEOR_SHOWER && "Геминиды" in it.title } }
        assertEquals(1, gem.size)
        assertTrue(gem.single().night.eveningDate in LocalDate.of(2026, 12, 13)..LocalDate.of(2026, 12, 14))
        // в ясные тёмные ночи есть цели
        assertTrue(cal.count { it.topTargets.isNotEmpty() } >= 40)
        assertTrue(cal.flatMap { it.topTargets }.all { it.reason.isNotBlank() && it.score in 1..100 })
    }

    @Test
    fun performanceFortyTwoNightsHundredSixtyTargets() {
        val rnd = Random(7)
        val extra = (targets.size until 160).map { i ->
            Target.Dso(DeepSkyObject("X$i", emptyList(), "x$i", DsoType.OPEN_CLUSTER, rnd.nextDouble(0.0, 360.0), rnd.nextDouble(-60.0, 80.0), 6.0, 20.0, 20.0, "", "", 2, null))
        }
        val many = targets + extra
        assertTrue(many.size >= 160)
        val forecast = OpenMeteo.parse(Fixtures.text("open_meteo_kyiv.json"), Instant.parse("2026-12-03T14:47:00Z"))
        build(days = 3, t = many) // прогрев JIT
        val t0 = System.nanoTime()
        val cal = build(forecast = forecast, t = many)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("calendar: 42 ночи × ${many.size} целей за $ms мс")
        assertEquals(42, cal.size)
        assertTrue(ms < 4000, "календарь строится $ms мс")
    }

    @Test
    fun dstNightsHaveNoDuplicatedOrMissingHours() {
        for (from in listOf(LocalDate.of(2026, 10, 24), LocalDate.of(2027, 3, 27))) {
            val cal = build(from = from, days = 3, t = emptyList())
            assertEquals(listOf(from, from.plusDays(1), from.plusDays(2)), cal.map { it.night.eveningDate })
            for (n in cal) {
                val times = n.hourly.map { it.time }
                assertEquals(times.size, times.toSet().size, "повторы часов в ночь ${n.night.eveningDate}")
                assertTrue(times.zipWithNext().all { (a, b) -> Duration.between(a, b) == Duration.ofHours(1) }, "пропуски: $times")
                // все целые часы между закатом и восходом на месте
                val first = times.first()
                val last = times.last()
                assertTrue(Duration.between(n.night.windowStart, first) in Duration.ZERO..Duration.ofHours(1))
                assertTrue(Duration.between(last, n.night.windowEnd) in Duration.ZERO..Duration.ofHours(1))
                assertEquals(n.night.eveningDate, n.night.windowStart.atZone(zone).toLocalDate())
                assertTrue(n.topTargets.isEmpty())
            }
            // первая ночь содержит переход: реальная длительность отличается от «настенной» ровно на час
            val change = cal[0].night
            val wall = Duration.between(change.windowStart.atZone(zone).toLocalDateTime(), change.windowEnd.atZone(zone).toLocalDateTime())
            val real = Duration.between(change.windowStart, change.windowEnd)
            assertEquals(60L, kotlin.math.abs(wall.toMinutes() - real.toMinutes()), "$from")
            for (n in cal) {
                val first = Math.floorDiv(n.night.windowStart.epochSecond + 3599, 3600L)
                val last = Math.floorDiv(n.night.windowEnd.epochSecond, 3600L)
                assertEquals((last - first + 1).toInt(), n.hourly.size, "ночь ${n.night.eveningDate}")
            }
        }
    }

    @Test
    fun forecastOnlyWithinHorizon() {
        val forecast = OpenMeteo.parse(Fixtures.text("open_meteo_kyiv.json"), Instant.parse("2026-12-03T14:47:00Z"))
        val cal = build(days = 20, forecast = forecast, t = targets.take(30))
        for (n in cal) {
            if (n.night.windowEnd <= forecast.horizon) assertTrue(n.hasForecast, "${n.night.eveningDate}")
            if (n.night.windowStart > forecast.horizon) assertFalse(n.hasForecast, "${n.night.eveningDate}")
            if (n.hasForecast) {
                assertTrue(n.hourly.all { it.weather != null && it.cloudFactor != null })
                val expected = n.bestWindow?.let { w ->
                    (w.maxScore * sqrt(min(1.0, w.duration.toMinutes() / 180.0))).roundToInt()
                } ?: 0
                assertEquals(expected, n.score, "${n.night.eveningDate}")
            } else {
                assertTrue(n.hourly.all { it.weather == null })
            }
        }
        assertTrue(cal.count { it.hasForecast } >= 14)
        assertTrue(cal.count { !it.hasForecast } >= 4)
    }

    @Test
    fun polarAndSouthernCalendarsWork() {
        val murmansk = GeoLocation(68.97, 33.08)
        val msk = ZoneId.of("Europe/Moscow")
        val june = build(loc = murmansk, z = msk, from = LocalDate.of(2027, 6, 18), days = 7, t = targets.take(40))
        assertTrue(june.all { it.night.kind == NightKind.POLAR_DAY && it.score == 0 && it.topTargets.isEmpty() && it.moonlessDarkHours == 0.0 })
        // полярная ночь у новолуния 9 декабря — много тёмных безлунных часов
        val dec = build(loc = murmansk, z = msk, from = LocalDate.of(2026, 12, 6), days = 7, t = targets.take(40))
        assertTrue(dec.all { it.night.kind == NightKind.POLAR_NIGHT })
        assertTrue(dec.any { it.moonlessDarkHours > 12.0 }, dec.map { it.moonlessDarkHours }.toString())
        // у полнолуния 24 декабря Луна на +25° склонения — на 69° с. ш. не заходит, безлунных часов нет
        val full = build(loc = murmansk, z = msk, from = LocalDate.of(2026, 12, 23), days = 1, t = emptyList()).single()
        assertEquals(NightKind.POLAR_NIGHT, full.night.kind)
        assertTrue(full.moonlessDarkHours < 1.0, "${full.moonlessDarkHours}")
        assertEquals(0, full.score)
        val sydney = build(loc = GeoLocation(-33.87, 151.21), z = ZoneId.of("Australia/Sydney"), days = 7)
        assertTrue(sydney.all { it.night.kind == NightKind.NORMAL })
        assertTrue(sydney.any { it.topTargets.isNotEmpty() })
        for (lat in listOf(-89.0, 89.0)) {
            val c = build(loc = GeoLocation(lat, 0.0), z = ZoneId.of("UTC"), from = LocalDate.of(2027, 3, 18), days = 5, t = targets.take(20))
            assertEquals(5, c.size)
        }
    }

    @Test
    fun calendarTextFollowsLanguage() {
        val ru = L10n.with(Lang.RU) { build(days = 2) }
        val en = L10n.with(Lang.EN) { build(days = 2) }
        val r = ru.first().topTargets.first().reason
        val e = en.first().topTargets.first().reason
        assertTrue(r != e)
        assertTrue(r.any { it in 'а'..'я' }, r)
        assertTrue(e.any { it in 'a'..'z' } && e.none { it in 'а'..'я' }, e)
    }
}
