package starguide.core.plan

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.testing.Fixtures
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NightTest {
    private val kyivZone = ZoneId.of("Europe/Kyiv")
    private val kyiv = GeoLocation(50.45, 30.52, 180.0)
    private val murmansk = GeoLocation(68.97, 33.08, 50.0)
    private val reykjavik = GeoLocation(64.15, -21.94, 30.0)

    private val places = mapOf(
        "kyiv" to (kyiv to kyivZone),
        "sydney" to (GeoLocation(-33.87, 151.21, 40.0) to ZoneId.of("Australia/Sydney")),
        "losangeles" to (GeoLocation(34.05, -118.24, 90.0) to ZoneId.of("America/Los_Angeles")),
        "quito" to (GeoLocation(-0.18, -78.47, 2850.0) to ZoneId.of("America/Guayaquil")),
    )

    @Test
    fun kyivDecember14MatchesSkyfield() {
        val nb = Night.bounds(kyiv, LocalDate.of(2026, 12, 14), kyivZone)
        assertEquals(NightKind.NORMAL, nb.kind)
        val fixture = Instant.parse("2026-12-14T15:57:03Z").let { approx ->
            Fixtures.element("twilight.json").jsonArray.map { it.jsonObject }
                .filter { it["place"]!!.jsonPrimitive.content == "kyiv" && it["event"]!!.jsonPrimitive.content == "astroDusk" }
                .map { Instant.parse(it["time"]!!.jsonPrimitive.content) }
                .minBy { Duration.between(it, approx).abs() }
        }
        val d = Duration.between(fixture, nb.astroDusk!!).abs()
        assertTrue(d < Duration.ofMinutes(2), "astroDusk ${nb.astroDusk} vs $fixture")
        // порядок событий нормальной ночи
        val seq = listOf(nb.sunset, nb.civilDusk, nb.nauticalDusk, nb.astroDusk, nb.astroDawn, nb.nauticalDawn, nb.civilDawn, nb.sunrise)
        assertTrue(seq.all { it != null })
        assertTrue(seq.filterNotNull().zipWithNext().all { (a, b) -> a < b }, seq.toString())
        assertEquals(nb.astroDusk, nb.darkStart)
        assertEquals(nb.astroDawn, nb.darkEnd)
        assertEquals(nb.sunset, nb.windowStart)
        assertEquals(nb.sunrise, nb.windowEnd)
        assertEquals(LocalDate.of(2026, 12, 14), nb.sunset!!.atZone(kyivZone).toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 15), nb.sunrise!!.atZone(kyivZone).toLocalDate())
    }

    @Test
    fun allSkyfieldTwilightEventsWithinTwoMinutes() {
        val cache = HashMap<Pair<String, LocalDate>, NightBounds>()
        var checked = 0
        var worst = Duration.ZERO
        for (e in Fixtures.element("twilight.json").jsonArray.map { it.jsonObject }) {
            val place = e["place"]!!.jsonPrimitive.content
            val (loc, zone) = places.getValue(place)
            val t = Instant.parse(e["time"]!!.jsonPrimitive.content)
            val date = Night.eveningDateOf(t, zone)
            val nb = cache.getOrPut(place to date) { Night.bounds(loc, date, zone) }
            val ours = when (val ev = e["event"]!!.jsonPrimitive.content) {
                "sunset" -> nb.sunset
                "sunrise" -> nb.sunrise
                "nauticalDusk" -> nb.nauticalDusk
                "nauticalDawn" -> nb.nauticalDawn
                "astroDusk" -> nb.astroDusk
                "astroDawn" -> nb.astroDawn
                else -> error("неизвестное событие $ev")
            }
            assertNotNull(ours, "$place $date ${e["event"]}")
            val d = Duration.between(t, ours).abs()
            if (d > worst) worst = d
            assertTrue(d < Duration.ofMinutes(2), "$place $date ${e["event"]}: $ours vs $t")
            checked++
        }
        assertTrue(checked > 1000, "проверено $checked")
        println("twilight: checked=$checked worst=$worst")
    }

    @Test
    fun murmanskPolarDayInJune() {
        val nb = Night.bounds(murmansk, LocalDate.of(2027, 6, 21), ZoneId.of("Europe/Moscow"))
        assertEquals(NightKind.POLAR_DAY, nb.kind)
        assertNull(nb.sunset); assertNull(nb.sunrise); assertNull(nb.astroDusk); assertNull(nb.nauticalDusk)
        assertNull(nb.darkStart); assertNull(nb.darkEnd)
        assertTrue(nb.windowStart < nb.windowEnd)
        assertTrue(nb.minSunAltDeg!! > 0.0)
    }

    @Test
    fun murmanskPolarNightInDecember() {
        val nb = Night.bounds(murmansk, LocalDate.of(2026, 12, 21), ZoneId.of("Europe/Moscow"))
        assertEquals(NightKind.POLAR_NIGHT, nb.kind)
        assertNull(nb.sunset); assertNull(nb.sunrise)
        val ds = assertNotNull(nb.darkStart)
        val de = assertNotNull(nb.darkEnd)
        assertTrue(ds < de)
        assertTrue(Duration.between(ds, de) > Duration.ofHours(12), "тёмных часов: ${Duration.between(ds, de)}")
        assertTrue(nb.windowStart < nb.windowEnd)
    }

    @Test
    fun reykjavikWhiteNightInJune() {
        val nb = Night.bounds(reykjavik, LocalDate.of(2027, 6, 1), ZoneId.of("Atlantic/Reykjavik"))
        assertTrue(nb.kind == NightKind.NO_NAUTICAL_DARKNESS || nb.kind == NightKind.NO_ASTRO_DARKNESS, "${nb.kind}")
        assertNull(nb.astroDusk)
        assertNotNull(nb.sunset); assertNotNull(nb.sunrise)
        assertTrue(nb.windowStart < nb.windowEnd)
        L10n.with(Lang.RU) { assertTrue("ночь" in nb.kind.description.lowercase() || "темнот" in nb.kind.description) }
    }

    @Test
    fun extremeLatitudesNeverThrow() {
        val rnd = Random(20261203)
        val zones = listOf(ZoneOffset.UTC, ZoneId.of("Pacific/Auckland"), ZoneId.of("America/Anchorage"), ZoneId.of("Pacific/Tongatapu"))
        for (lat in listOf(-90.0, -89.0, -78.0, -66.6, -60.0, 60.0, 66.6, 72.0, 78.0, 89.0, 90.0)) {
            repeat(25) {
                val date = LocalDate.of(2026, 1, 1).plusDays(rnd.nextLong(0, 3 * 365))
                val lon = rnd.nextDouble(-180.0, 180.0)
                val zone = zones[rnd.nextInt(zones.size)]
                val nb = Night.bounds(GeoLocation(lat, lon), date, zone)
                assertTrue(nb.windowStart < nb.windowEnd, "$lat $lon $date")
                assertEquals(nb.darkStart == null, nb.darkEnd == null, "$lat $date ${nb.kind}")
                if (nb.darkStart != null) assertTrue(nb.darkStart!! < nb.darkEnd!!, "$lat $date $nb")
                if (nb.kind == NightKind.POLAR_DAY) assertNull(nb.darkStart)
                if (nb.kind == NightKind.NORMAL) assertNotNull(nb.astroDusk ?: nb.astroDawn, "$lat $date")
                val moon = Moon.info(GeoLocation(lat, lon), nb.windowStart)
                assertTrue(moon.illumination in 0.0..1.0)
            }
        }
    }

    @Test
    fun deepPolarNightIsDarkAllWindow() {
        // −89° в июне: Солнце ≈ −23° весь день
        val nb = Night.bounds(GeoLocation(-89.0, 0.0), LocalDate.of(2027, 6, 21), ZoneOffset.UTC)
        assertEquals(NightKind.POLAR_NIGHT, nb.kind)
        assertEquals(nb.windowStart, nb.darkStart)
        assertEquals(nb.windowEnd, nb.darkEnd)
        val sky = SkyModel(GeoLocation(-89.0, 0.0))
        assertTrue(sky.body(starguide.core.sky.Body.SUN, nb.windowStart, refraction = false).altDeg < -18.0)
        // Солнце не восходит: тёмные — все сутки, а не 12 часов «18:00–06:00»
        val hours = Duration.between(nb.darkStart, nb.darkEnd).toMinutes() / 60.0
        assertTrue(abs(hours - 24.0) < 0.5, "тёмных часов $hours")
        assertEquals(nb.windowStart to nb.windowEnd, nb.astroDark)
        // соседние ночи стыкуются без пропусков и наложений
        val next = Night.bounds(GeoLocation(-89.0, 0.0), LocalDate.of(2027, 6, 22), ZoneOffset.UTC)
        assertTrue(Duration.between(nb.windowEnd, next.windowStart).abs() < Duration.ofMinutes(1))
    }

    @Test
    fun placeInItsOwnZoneKeepsTheEveningDate() {
        // пояс далеко от солнечного времени (Тонга: UTC+13 при долготе −175°) — ночь по-прежнему у вечера этой даты
        val tonga = ZoneId.of("Pacific/Tongatapu")
        val nb = Night.bounds(GeoLocation(-21.14, -175.2), LocalDate.of(2026, 12, 14), tonga)
        assertEquals(LocalDate.of(2026, 12, 14), nb.sunset!!.atZone(tonga).toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 15), nb.sunrise!!.atZone(tonga).toLocalDate())
    }

    @Test
    fun eveningDateOfUsesLocalNoon() {
        fun at(s: String) = LocalDateTime.parse(s).atZone(kyivZone).toInstant()
        assertEquals(LocalDate.of(2026, 12, 14), Night.eveningDateOf(at("2026-12-15T02:00"), kyivZone))
        assertEquals(LocalDate.of(2026, 12, 14), Night.eveningDateOf(at("2026-12-15T11:59"), kyivZone))
        assertEquals(LocalDate.of(2026, 12, 15), Night.eveningDateOf(at("2026-12-15T12:00"), kyivZone))
        assertEquals(LocalDate.of(2026, 12, 14), Night.eveningDateOf(at("2026-12-14T23:30"), kyivZone))
    }

    @Test
    fun moonInfoAndPhaseNames() {
        val newMoon = Moon.info(kyiv, Instant.parse("2026-12-09T00:51:51Z"))
        assertTrue(newMoon.illumination < 0.02)
        val full = Moon.info(kyiv, Instant.parse("2026-12-24T01:28:14Z"))
        assertTrue(full.illumination > 0.98)
        assertTrue(abs(full.phaseDeg - 180.0) < 1.0)
        assertTrue(full.rise != null || full.set != null)
        for (m in listOf(newMoon, full)) {
            m.rise?.let { assertTrue(it > Instant.parse("2026-12-09T00:00:00Z")) }
        }
        L10n.with(Lang.RU) {
            assertEquals("Новолуние", Moon.phaseName(2.0))
            assertEquals("Растущий серп", Moon.phaseName(45.0))
            assertEquals("Первая четверть", Moon.phaseName(91.0))
            assertEquals("Растущая Луна", Moon.phaseName(135.0))
            assertEquals("Полнолуние", Moon.phaseName(181.0))
            assertEquals("Убывающая Луна", Moon.phaseName(225.0))
            assertEquals("Последняя четверть", Moon.phaseName(269.0))
            assertEquals("Убывающий серп", Moon.phaseName(315.0))
            assertEquals("Новолуние", Moon.phaseName(358.0))
            assertEquals("Полнолуние", Moon.info(kyiv, Instant.parse("2026-12-24T01:28:14Z")).phaseName)
        }
        L10n.with(Lang.EN) {
            assertEquals("Full Moon", Moon.phaseName(180.0))
            assertEquals("Waxing crescent", Moon.phaseName(45.0))
        }
        L10n.with(Lang.UK) {
            assertEquals("Повня", Moon.phaseName(180.0))
            assertEquals("Молодик", Moon.phaseName(0.0))
        }
    }

    @Test
    fun kindDescriptionsAreLocalized() {
        for (k in NightKind.entries) {
            val ru = L10n.with(Lang.RU) { k.description }
            val en = L10n.with(Lang.EN) { k.description }
            val uk = L10n.with(Lang.UK) { k.description }
            assertTrue(ru.isNotBlank() && en.isNotBlank() && uk.isNotBlank())
            assertTrue(ru != en && uk != en, k.name)
        }
        L10n.with(Lang.RU) { assertEquals("Полярный день: Солнце не заходит", NightKind.POLAR_DAY.description) }
    }
}
