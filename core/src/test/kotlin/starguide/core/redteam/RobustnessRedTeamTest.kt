package starguide.core.redteam

import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalCodec
import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.plan.Night
import starguide.core.plan.ShootingCalendar
import starguide.core.plan.Target
import starguide.core.sky.GeoLocation
import starguide.core.weather.OpenMeteo
import starguide.core.weather.WeatherFormatException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Красная команда: устойчивость `core` к необычным, но реальным условиям.
 * Каждый тест здесь падает на текущем коде и описывает ожидаемое поведение.
 */
class RobustnessRedTeamTest {

    // ---------- Поиск по каталогу ----------

    /**
     * Русская/украинская раскладка: «М31» набирается кириллической «М» (U+041C) — так же пишут в русской литературе.
     * Ожидается та же галактика Андромеды, что и для латинского «M31»; сейчас — пустой список.
     */
    @Test
    fun `search - Cyrillic M designation finds the Messier object`() {
        val c = Catalog.default
        assertEquals("M31", c.search("M31", 5).firstOrNull()?.id, "латинская M — контроль")
        assertEquals("M31", c.search("\u041C31", 5).firstOrNull()?.id, "кириллическая «М31»")
        assertEquals("M42", c.search("\u041C 42", 5).firstOrNull()?.id, "кириллическая «М 42»")
        assertEquals("M45", c.search("\u043C45", 5).firstOrNull()?.id, "строчная кириллическая «м45»")
    }

    /**
     * Защита «m3 не должна находить M31» смотрит на символ k[q.length], но применяется и к совпадению в середине ключа,
     * где этот индекс ничего не значит: запрос «7000» не находит NGC 7000, «224» — NGC 224 (M31),
     * хотя «31» находит звёзды «31 Vul», «31 Ori».
     */
    @Test
    fun `search - bare NGC number finds the object`() {
        val c = Catalog.default
        assertTrue(c.search("7000", 10).any { it.id == "NGC7000" }, "«7000» → NGC 7000: ${c.search("7000", 10).map { it.id }}")
        assertTrue(c.search("224", 10).any { it.id == "M31" }, "«224» → NGC 224 = M31: ${c.search("224", 10).map { it.id }}")
    }

    // ---------- Погода ----------

    /**
     * Контракт [OpenMeteo.parse]: «бросает WeatherFormatException, если ответ — не прогноз», нечитаемые часы пропускаются.
     * Время за пределами Instant (мусор/ответ прокси) даёт java.time.DateTimeException, которую репозиторий погоды
     * не ловит (см. app-тест) — падение экрана «План».
     */
    @Test
    fun `weather - out-of-range unix time is skipped or reported as format error`() {
        val body = """{"latitude":50.45,"longitude":30.52,"hourly":{"time":[1764547200,99999999999999999],"cloud_cover":[10,20]}}"""
        val r = runCatching { OpenMeteo.parse(body, Instant.parse("2026-12-01T00:00:00Z")) }
        val e = r.exceptionOrNull()
        assertTrue(e == null || e is WeatherFormatException, "ожидался прогноз или WeatherFormatException, получено $e")
    }

    // ---------- Ночи и часовые пояса ----------

    /**
     * Планирование поездки: место — Берлин, пояс — телефона в Окленде (поле Place.zoneId = null, прогноза ещё нет,
     * PlanSource берёт ZoneId.systemDefault()). Вечер «12 дек» и «13 дек» дают ОДНУ и ту же ночь (по уравнению
     * времени солнечная полночь переходит через местный полдень), а 5 апреля (конец летнего времени в NZ) одна ночь
     * пропадает. В календаре — дубль ночи и пропуск другой.
     */
    @Test
    fun `nights - consecutive evenings in a far-away phone zone are distinct nights`() {
        val berlin = GeoLocation(52.52, 13.40)
        val auckland = ZoneId.of("Pacific/Auckland")
        val a = Night.bounds(berlin, LocalDate.of(2026, 12, 12), auckland)
        val b = Night.bounds(berlin, LocalDate.of(2026, 12, 13), auckland)
        assertTrue(a.sunset != b.sunset, "две даты — одна и та же ночь: закат ${a.sunset}")

        val bad = ArrayList<String>()
        var prev = Night.bounds(berlin, LocalDate.of(2026, 1, 1), auckland).windowStart
        for (i in 1 until 366) {
            val d = LocalDate.of(2026, 1, 1).plusDays(i.toLong())
            val s = Night.bounds(berlin, d, auckland).windowStart
            val h = Duration.between(prev, s).toHours()
            if (h !in 20..28) bad += "$d: ${h} ч после предыдущей"
            prev = s
        }
        assertTrue(bad.isEmpty(), "ночи подряд должны идти через ~24 ч: $bad")
    }

    /** То же на уровне календаря на 42 ночи: Киев, телефон в Гонолулу (июнь). */
    @Test
    fun `calendar - 42 nights in a far-away phone zone have no duplicated night`() {
        val cal = L10n.with(Lang.EN) {
            ShootingCalendar.build(
                GeoLocation(50.45, 30.52), ZoneId.of("Pacific/Honolulu"), LocalDate.of(2026, 6, 1), 42, null,
                Target.all(Catalog.default), CameraLens.FALLBACK, SkyBrightness.SUBURB, emptySet(),
            )
        }
        val starts = cal.map { it.night.windowStart }
        val dup = cal.groupBy { it.night.windowStart }.filterValues { it.size > 1 }.mapValues { (_, v) -> v.map { it.night.eveningDate } }
        assertEquals(starts.size, starts.toSet().size, "одна и та же ночь под разными датами: $dup")
    }

    // ---------- Журнал ----------

    /**
     * Экспорт журнала, открытый и сохранённый в Блокноте Windows (UTF-8 с BOM), при импорте объявляется «повреждённым».
     */
    @Test
    fun `journal - UTF-8 BOM from a text editor is accepted on import`() {
        val json = JournalCodec.encode(starguide.core.journal.JournalFile(entries = emptyList()))
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + json.toByteArray(Charsets.UTF_8)
        val r = runCatching { JournalCodec.decode(withBom.inputStream()) }
        assertTrue(r.isSuccess, "BOM отвергнут: ${r.exceptionOrNull()?.message}")
    }
}
