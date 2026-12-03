package starguide.core.plan

import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.sky.GeoLocation
import starguide.core.testing.Fixtures
import starguide.core.weather.OpenMeteo
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IcsTest {
    private val zone = ZoneId.of("Europe/Kyiv")
    private val now = Instant.parse("2026-12-03T15:00:00Z")
    private val nights by lazy {
        val forecast = OpenMeteo.parse(Fixtures.text("open_meteo_kyiv.json"), Instant.parse("2026-12-03T14:47:00Z"))
        L10n.with(Lang.RU) {
            ShootingCalendar.build(GeoLocation(50.45, 30.52), zone, LocalDate.of(2026, 12, 3), 24, forecast,
                Target.all(Catalog.default), CameraLens.FALLBACK, SkyBrightness.RURAL, emptySet())
        }
    }

    private fun utf8Strict(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: Exception) {
        false
    }

    private fun checkWellFormed(ics: String) {
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\n"))
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"))
        assertTrue(Regex("(?<!\r)\n").find(ics) == null, "голый LF")
        assertTrue(Regex("\r(?!\n)").find(ics) == null, "голый CR")
        val lines = ics.removeSuffix("\r\n").split("\r\n")
        for (l in lines) {
            val bytes = l.toByteArray(Charsets.UTF_8)
            assertTrue(bytes.size <= 75, "строка длиннее 75 октетов (${bytes.size}): $l")
            assertTrue(utf8Strict(bytes), "сгиб разрезал символ UTF-8: $l")
        }
        assertEquals(lines.count { it == "BEGIN:VEVENT" }, lines.count { it == "END:VEVENT" })
    }

    @Test
    fun structureAndCounts() {
        assertTrue(nights.any { it.score >= 60 }, nights.map { it.score }.toString())
        assertTrue(nights.any { it.score < 60 })
        val ics = L10n.with(Lang.RU) { Ics.export(nights, zone, minScore = 60, now = now) }
        checkWellFormed(ics)
        val events = Regex("BEGIN:VEVENT").findAll(ics).count()
        assertEquals(nights.count { it.score >= 60 }, events)
        val all = L10n.with(Lang.RU) { Ics.export(nights, zone, minScore = 0, now = now) }
        checkWellFormed(all)
        assertEquals(nights.size, Regex("BEGIN:VEVENT").findAll(all).count())

        val unfolded = all.replace("\r\n ", "")
        val ulines = unfolded.split("\r\n")
        assertTrue("VERSION:2.0" in ulines)
        assertTrue(ulines.any { it.startsWith("PRODID:") })
        assertTrue("UID:2026-12-03@starguide" in ulines, ulines.filter { it.startsWith("UID") }.toString())
        assertEquals(nights.size, ulines.count { it == "DTSTAMP:20261203T150000Z" })
        assertTrue(ulines.filter { it.startsWith("DTSTART:") || it.startsWith("DTEND:") }.all { Regex("DT(START|END):\\d{8}T\\d{6}Z").matches(it) })
        // запятые и точки с запятой в тексте экранированы
        val texts = ulines.filter { it.startsWith("SUMMARY:") || it.startsWith("DESCRIPTION:") || it.startsWith("LOCATION:") }
        assertTrue(texts.any { "\\," in it }, "в тексте должны быть экранированные запятые")
        for (t in texts) {
            val value = t.substringAfter(':')
            assertTrue(Regex("(?<!\\\\)[,;]").find(value.replace("\\\\", "")) == null, "неэкранированный разделитель: $t")
        }
        assertTrue(texts.any { "Луна" in it })
    }

    @Test
    fun escapingAndFolding() {
        assertEquals("a\\,b\\;c\\\\d\\ne\\nf", Ics.escape("a,b;c\\d\ne\r\nf"))
        val long = "DESCRIPTION:" + Ics.escape("Ёжик в тумане, звёзды; 🌙 Луна — ${"щ".repeat(7)}, ".repeat(12))
        val folded = Ics.fold(long)
        val physical = folded.split("\r\n")
        assertTrue(physical.size > 5)
        for ((i, l) in physical.withIndex()) {
            val b = l.toByteArray(Charsets.UTF_8)
            assertTrue(b.size <= 75, "${b.size}: $l")
            assertTrue(utf8Strict(b))
            if (i > 0) assertTrue(l.startsWith(" "))
        }
        assertEquals(long, folded.replace("\r\n ", ""))
        // короткая строка не сгибается
        assertEquals("SUMMARY:x", Ics.fold("SUMMARY:x"))
        // ровно 75 октетов — без сгиба, 76 — со сгибом
        assertEquals(1, Ics.fold("X".repeat(75)).split("\r\n").size)
        assertEquals(2, Ics.fold("X".repeat(76)).split("\r\n").size)
    }

    @Test
    fun textFollowsLanguage() {
        val en = L10n.with(Lang.EN) { Ics.export(nights, zone, minScore = 0, now = now) }.replace("\r\n ", "")
        val uk = L10n.with(Lang.UK) { Ics.export(nights, zone, minScore = 0, now = now) }.replace("\r\n ", "")
        assertTrue("Moon:" in en, en.take(2000))
        assertTrue("Місяць" in uk)
        checkWellFormed(L10n.with(Lang.UK) { Ics.export(nights, zone, minScore = 0, now = now) })
        assertTrue(Ics.export(emptyList(), zone, now = now).let { it.startsWith("BEGIN:VCALENDAR\r\n") && "VEVENT" !in it })
    }
}
