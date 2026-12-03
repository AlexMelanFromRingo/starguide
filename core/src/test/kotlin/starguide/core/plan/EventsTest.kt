package starguide.core.plan

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.geoVector
import io.github.cosinekitty.astronomy.searchRelativeLongitude
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.sky.toAeTime
import starguide.core.sky.toInstant
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.acos
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.github.cosinekitty.astronomy.Body as AeBody

class EventsTest {
    private val kyiv = GeoLocation(50.45, 30.52, 180.0)
    private val sydney = GeoLocation(-33.87, 151.21, 40.0)
    private val dec1 = Instant.parse("2026-12-01T00:00:00Z")
    private val jan31 = Instant.parse("2027-01-31T23:59:59Z")

    private fun near(a: Instant, b: Instant, d: Duration) = Duration.between(a, b).abs() <= d

    @Test
    fun moonPhasesDecemberJanuary() {
        val ev = L10n.with(Lang.RU) { EventFinder.find(kyiv, dec1, jan31) }
        assertTrue(ev.zipWithNext().all { (a, b) -> a.time <= b.time }, "события не отсортированы")
        assertTrue(ev.all { it.time >= dec1 && it.time <= jan31 })
        val newMoons = ev.filter { it.kind == EventKind.NEW_MOON }
        assertTrue(newMoons.any { near(it.time, Instant.parse("2026-12-09T00:51:51Z"), Duration.ofDays(1)) }, newMoons.toString())
        val full = ev.filter { it.kind == EventKind.FULL_MOON }
        assertTrue(full.any { near(it.time, Instant.parse("2026-12-24T01:28:14Z"), Duration.ofDays(1)) }, full.toString())
        // точнее: моменты фаз совпадают со Skyfield до минут
        assertTrue(newMoons.any { near(it.time, Instant.parse("2026-12-09T00:51:51Z"), Duration.ofMinutes(3)) })
        assertEquals(2, newMoons.size)
        assertEquals(2, full.size)
        assertEquals("Новолуние", newMoons.first().title)
        for (e in ev) {
            assertTrue(e.importance in 1..3)
            assertTrue(e.title.isNotBlank() && e.detail.isNotBlank(), e.toString())
        }
    }

    @Test
    fun meteorShowerPeaks() {
        assertEquals(10, MeteorShowers.ALL.size)
        assertEquals(10, MeteorShowers.ALL.map { it.id }.toSet().size)
        val gem = MeteorShowers.ALL.first { it.id == "GEM" }
        assertEquals(262.2, gem.peakSolarLonDeg)
        assertTrue(near(MeteorShowers.peakTime(gem, 2026), Instant.parse("2026-12-14T12:00:00Z"), Duration.ofHours(36)))
        val per = MeteorShowers.ALL.first { it.id == "PER" }
        val perDate = MeteorShowers.peakTime(per, 2027).atZone(ZoneOffset.UTC).toLocalDate()
        assertTrue(perDate.monthValue == 8 && perDate.dayOfMonth in 12..13, "Персеиды 2027: $perDate")
        // Квадрантиды — в начале января того же года, Урсиды — в конце декабря
        val qua = MeteorShowers.peakTime(MeteorShowers.ALL.first { it.id == "QUA" }, 2027).atZone(ZoneOffset.UTC).toLocalDate()
        assertTrue(qua.year == 2027 && qua.monthValue == 1 && qua.dayOfMonth in 2..5, "$qua")
        val urs = MeteorShowers.peakTime(MeteorShowers.ALL.first { it.id == "URS" }, 2026).atZone(ZoneOffset.UTC).toLocalDate()
        assertTrue(urs.year == 2026 && urs.monthValue == 12 && urs.dayOfMonth in 21..23, "$urs")
        for (s in MeteorShowers.ALL) {
            for (y in 2025..2030) assertTrue(MeteorShowers.peakTime(s, y).atZone(ZoneOffset.UTC).year == y, "${s.id} $y")
            assertTrue(s.zhr > 0)
            assertTrue(s.radiantDecDeg in -90.0..90.0 && s.radiantRaDeg in 0.0..360.0)
        }
        L10n.with(Lang.RU) { assertEquals("Геминиды", gem.name) }
        L10n.with(Lang.EN) { assertEquals("Geminids", gem.name) }
        L10n.with(Lang.UK) { assertEquals("Геміниди", gem.name) }
    }

    @Test
    fun geminidsEventIsLocalizedAndMentionsMoon() {
        fun gem(lang: Lang) = L10n.with(lang) {
            EventFinder.find(kyiv, dec1, jan31).single { it.kind == EventKind.METEOR_SHOWER && it.time.atZone(ZoneOffset.UTC).dayOfMonth == 14 }
        }
        val ru = gem(Lang.RU)
        assertTrue("Геминиды" in ru.title, ru.title)
        assertTrue("Луна" in ru.detail && "%" in ru.detail, ru.detail)
        assertTrue("150" in ru.detail)
        val en = gem(Lang.EN)
        assertEquals("Geminids meteor shower peak", en.title)
        assertTrue("Moon" in en.detail, en.detail)
        val uk = gem(Lang.UK)
        assertEquals("Пік метеорного потоку Геміниди", uk.title)
        assertTrue("Місяць" in uk.detail, uk.detail)
        assertEquals(ru.time, en.time)
        assertEquals(3, ru.importance)
    }

    @Test
    fun jupiterOppositionIn2027() {
        val from = Instant.parse("2027-01-01T00:00:00Z")
        val to = Instant.parse("2027-12-31T23:59:59Z")
        val ev = L10n.with(Lang.RU) { EventFinder.find(kyiv, from, to) }
        val opp = ev.filter { it.kind == EventKind.OPPOSITION }
        val jup = assertNotNull(opp.firstOrNull { it.targetId == "BODY:JUPITER" }, opp.toString())
        val ae = searchRelativeLongitude(AeBody.Jupiter, 0.0, from.toAeTime()).toInstant()
        assertTrue(near(jup.time, ae, Duration.ofDays(2)), "${jup.time} vs $ae")
        assertTrue("Юпитер" in jup.title, jup.title)
        assertEquals(3, jup.importance)
        // за год — и сезоны, и элонгации Меркурия (несколько), и Венеры
        assertEquals(4, ev.count { it.kind == EventKind.SEASON })
        assertTrue(ev.count { it.kind == EventKind.ELONGATION && it.targetId == "BODY:MERCURY" } >= 5)
        assertTrue(ev.count { it.kind == EventKind.FULL_MOON } in 12..13)
        assertTrue(ev.count { it.kind == EventKind.METEOR_SHOWER } == 10)
    }

    @Test
    fun seasonNamesDependOnHemisphere() {
        val k = L10n.with(Lang.RU) { EventFinder.find(kyiv, dec1, jan31) }.single { it.kind == EventKind.SEASON }
        assertEquals("Зимнее солнцестояние", k.title)
        assertTrue(near(k.time, Instant.parse("2026-12-21T20:50:00Z"), Duration.ofMinutes(30)), "${k.time}")
        val s = L10n.with(Lang.RU) { EventFinder.find(sydney, dec1, jan31) }.single { it.kind == EventKind.SEASON }
        assertEquals("Летнее солнцестояние", s.title)
        assertEquals("Winter solstice", L10n.with(Lang.EN) { EventFinder.find(kyiv, dec1, jan31) }.single { it.kind == EventKind.SEASON }.title)
    }

    @Test
    fun eclipses2026() {
        val from = Instant.parse("2026-01-01T00:00:00Z")
        val to = Instant.parse("2026-12-31T23:59:59Z")
        val ev = L10n.with(Lang.RU) { EventFinder.find(kyiv, from, to) }
        val lunar = ev.filter { it.kind == EventKind.LUNAR_ECLIPSE }
        // 3 марта 2026 — полное лунное затмение, 28 августа 2026 — частное
        assertTrue(lunar.any { near(it.time, Instant.parse("2026-03-03T11:33:00Z"), Duration.ofHours(1)) && "Полное" in it.title }, lunar.toString())
        assertTrue(lunar.any { near(it.time, Instant.parse("2026-08-28T04:13:00Z"), Duration.ofHours(1)) }, lunar.toString())
        // 12 августа 2026 — солнечное затмение, в Мадриде видно (почти полное)
        val madrid = GeoLocation(40.42, -3.70, 650.0)
        val solar = EventFinder.find(madrid, from, to).filter { it.kind == EventKind.SOLAR_ECLIPSE }
        assertTrue(solar.any { near(it.time, Instant.parse("2026-08-12T18:30:00Z"), Duration.ofHours(2)) }, solar.toString())
        // в Сиднее его не видно
        val syd = EventFinder.find(sydney, Instant.parse("2026-08-01T00:00:00Z"), Instant.parse("2026-08-31T00:00:00Z"))
        assertTrue(syd.none { it.kind == EventKind.SOLAR_ECLIPSE })
    }

    @Test
    fun conjunctionsAreRealCloseApproaches() {
        val from = Instant.parse("2026-01-01T00:00:00Z")
        val to = Instant.parse("2027-12-31T00:00:00Z")
        val conj = L10n.with(Lang.EN) { EventFinder.find(kyiv, from, to) }.filter { it.kind == EventKind.CONJUNCTION }
        assertTrue(conj.isNotEmpty(), "за два года должно быть хотя бы одно тесное соединение планет")
        for (c in conj) {
            val bodies = Body.PLANETS.filter { it.names.en in c.title }
            assertEquals(2, bodies.size, c.toString())
            assertTrue(c.targetId in bodies.map { it.id }, c.toString())
            fun sep(t: Instant): Double {
                val a = geoVector(bodies[0].ae, t.toAeTime(), Aberration.Corrected)
                val b = geoVector(bodies[1].ae, t.toAeTime(), Aberration.Corrected)
                val cos = (a.x * b.x + a.y * b.y + a.z * b.z) / sqrt((a.x * a.x + a.y * a.y + a.z * a.z) * (b.x * b.x + b.y * b.y + b.z * b.z))
                return Math.toDegrees(acos(cos.coerceIn(-1.0, 1.0)))
            }
            val s0 = sep(c.time)
            assertTrue(s0 < 3.0, "${c.title}: $s0°")
            assertTrue(sep(c.time.minus(Duration.ofHours(12))) >= s0 - 1e-6 && sep(c.time.plus(Duration.ofHours(12))) >= s0 - 1e-6, "не минимум: $c")
        }
        println("conjunctions 2026–2027: " + conj.joinToString { "${it.time} ${it.title}" })
    }

    @Test
    fun milkyWaySeasonFromSydney() {
        val from = Instant.parse("2027-01-01T00:00:00Z")
        val to = Instant.parse("2027-12-31T23:59:59Z")
        val mw = EventFinder.find(sydney, from, to).filter { it.kind == EventKind.MILKY_WAY_SEASON }
        assertEquals(2, mw.size, mw.toString())
        val (start, end) = mw
        assertTrue(start.time < end.time)
        assertEquals("GC", start.targetId)
        // в момент события: Солнце ниже −18°, центр Галактики выше 10°
        val sky = SkyModel(sydney)
        for (e in mw) {
            val sun = sky.body(Body.SUN, e.time, refraction = false).altDeg
            val gc = sky.fixed(266.4168, -29.0078, e.time).altDeg
            assertTrue(sun <= -17.5 && gc >= 9.5, "${e.time}: sun=$sun gc=$gc")
        }
        // сезон в южном полушарии — долгий: с начала года до осени
        assertTrue(start.time.atZone(ZoneOffset.UTC).monthValue <= 3, "${start.time}")
        assertTrue(end.time.atZone(ZoneOffset.UTC).monthValue >= 9, "${end.time}")
    }

    @Test
    fun noThrowAtPolesAndFast() {
        val t0 = System.nanoTime()
        for (lat in listOf(-90.0, -70.0, 0.0, 69.0, 90.0)) {
            val ev = EventFinder.find(GeoLocation(lat, 10.0), dec1, jan31)
            assertTrue(ev.isNotEmpty())
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("events: 5 мест × 2 месяца за $ms мс")
        assertTrue(ms < 5000, "слишком медленно: $ms мс")
        assertTrue(EventFinder.find(kyiv, jan31, dec1).isEmpty())
    }
}
